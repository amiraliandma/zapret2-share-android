package com.zapret.share;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * Mixed SOCKS5 (CONNECT, no auth) + HTTP proxy (CONNECT + plain forwarding). TCP only, no root.
 * For TLS tunnels (port 443) the first client payload (ClientHello) is written in two TCP segments
 * so DPI that only inspects the first segment cannot see the full SNI.
 */
final class ProxyServer {
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int HEAD_LIMIT = 131072;
    private static final int TLS_SPLIT = 3;
    private static final int TLS_PAUSE_MS = 10;

    private final int port;
    private volatile boolean running;
    private ServerSocket server;
    private final Set<Socket> clients = Collections.synchronizedSet(new HashSet<Socket>());

    ProxyServer(int port) {
        this.port = port;
    }

    void start() throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress("0.0.0.0", port), 128);
        server = ss;
        running = true;
        Thread t = new Thread(this::acceptLoop, "proxy-accept");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        synchronized (clients) {
            for (Socket s : clients) closeQuietly(s);
            clients.clear();
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket c = server.accept();
                clients.add(c);
                Thread t = new Thread(() -> {
                    try {
                        handle(c);
                    } finally {
                        clients.remove(c);
                    }
                }, "proxy-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket c) {
        Socket s = null;
        boolean[] split = {false};
        try {
            c.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(c.getInputStream(), 16384);
            OutputStream out = c.getOutputStream();
            int first = in.read();
            if (first < 0) return;
            if (first == 0x05) {
                s = socks(in, out, split);
            } else {
                s = http(first, in, out, split);
            }
            if (s != null) relay(c, s, in, split[0]);
        } catch (Exception ignored) {
        } finally {
            closeQuietly(s);
            closeQuietly(c);
        }
    }

    // ------------------------------------------------------------------ SOCKS5
    private Socket socks(InputStream in, OutputStream out, boolean[] split) throws IOException {
        int nm = in.read();
        if (nm < 0) return null;
        byte[] methods = readFully(in, nm);
        boolean ok = false;
        for (byte m : methods) if (m == 0) ok = true;
        out.write(new byte[]{0x05, (byte) (ok ? 0x00 : 0xFF)});
        out.flush();
        if (!ok) return null;

        byte[] h = readFully(in, 4);
        int cmd = h[1];
        int atyp = h[3];
        String host;
        if (atyp == 1) {
            host = InetAddress.getByAddress(readFully(in, 4)).getHostAddress();
        } else if (atyp == 3) {
            int len = in.read();
            if (len < 0) return null;
            host = new String(readFully(in, len), StandardCharsets.US_ASCII);
        } else if (atyp == 4) {
            host = InetAddress.getByAddress(readFully(in, 16)).getHostAddress();
        } else {
            socksReply(out, 0x08);
            return null;
        }
        byte[] pb = readFully(in, 2);
        int dport = ((pb[0] & 0xFF) << 8) | (pb[1] & 0xFF);
        if (cmd != 1) {
            socksReply(out, 0x07);
            return null;
        }
        Socket s;
        try {
            s = connect(host, dport);
        } catch (IOException e) {
            socksReply(out, 0x05);
            return null;
        }
        socksReply(out, 0x00);
        split[0] = dport == 443;
        return s;
    }

    private static void socksReply(OutputStream out, int rep) throws IOException {
        out.write(new byte[]{0x05, (byte) rep, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
        out.flush();
    }

    // ------------------------------------------------------------------ HTTP
    private Socket http(int first, InputStream in, OutputStream out, boolean[] split) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        head.write(first);
        int b = first;
        int matched = 0;
        final int[] pattern = {13, 10, 13, 10};
        while (matched < 4) {
            b = in.read();
            if (b < 0) return null;
            head.write(b);
            if (head.size() > HEAD_LIMIT) return null;
            if (b == pattern[matched]) matched++;
            else matched = (b == 13) ? 1 : 0;
        }
        String[] lines = new String(head.toByteArray(), StandardCharsets.ISO_8859_1).split("\\r\\n");
        String[] req = lines[0].split(" ", 3);
        if (req.length < 3) {
            sendError(out, "400 Bad Request", "");
            return null;
        }
        String method = req[0];
        String target = req[1];

        if ("CONNECT".equalsIgnoreCase(method)) {
            String[] hp = splitHostPort(target, 443);
            int cport = 443;
            try {
                cport = Integer.parseInt(hp[1]);
            } catch (NumberFormatException ignored) {
            }
            Socket s;
            try {
                s = connect(hp[0], cport);
            } catch (Exception e) {
                sendError(out, "502 Bad Gateway", "");
                return null;
            }
            try {
                out.write("HTTP/1.1 200 Connection Established\r\nProxy-Agent: zapret-share\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            } catch (IOException e) {
                closeQuietly(s);
                throw e;
            }
            split[0] = cport == 443;
            return s;
        }

        // plain HTTP forwarding
        String host = null;
        int dport = 80;
        String path = target;
        String lower = target.toLowerCase();
        if (lower.startsWith("http://")) {
            String rest = target.substring(7);
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            path = slash < 0 ? "/" : rest.substring(slash);
            String[] hp = splitHostPort(authority, 80);
            host = hp[0];
            try {
                dport = Integer.parseInt(hp[1]);
            } catch (NumberFormatException ignored) {
            }
        }
        StringBuilder fwd = new StringBuilder();
        fwd.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        long clen = -1;
        String hhost = null;
        for (int i = 1; i < lines.length; i++) {
            String ln = lines[i];
            int c = ln.indexOf(':');
            if (c <= 0) continue;
            String k = ln.substring(0, c).trim();
            String v = ln.substring(c + 1).trim();
            String kl = k.toLowerCase();
            if (kl.equals("proxy-connection") || kl.equals("proxy-authorization") || kl.equals("connection")) continue;
            if (kl.equals("transfer-encoding") && v.toLowerCase().contains("chunked")) {
                sendError(out, "411 Length Required", "chunked request bodies are not supported; use CONNECT/HTTPS");
                return null;
            }
            if (kl.equals("content-length")) {
                try {
                    clen = Long.parseLong(v);
                } catch (NumberFormatException ignored) {
                }
            }
            if (kl.equals("host")) hhost = v;
            fwd.append(k).append(": ").append(v).append("\r\n");
        }
        if (host == null) {
            if (hhost == null) {
                sendError(out, "400 Bad Request", "missing Host header");
                return null;
            }
            String[] hp = splitHostPort(hhost, 80);
            host = hp[0];
            try {
                dport = Integer.parseInt(hp[1]);
            } catch (NumberFormatException ignored) {
            }
        }
        fwd.append("Connection: close\r\n\r\n");

        Socket s;
        try {
            s = connect(host, dport);
        } catch (IOException e) {
            sendError(out, "502 Bad Gateway", "");
            return null;
        }
        try {
            OutputStream so = s.getOutputStream();
            so.write(fwd.toString().getBytes(StandardCharsets.ISO_8859_1));
            so.flush();
            byte[] buf = new byte[16384];
            long need = clen;
            while (need > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, need));
                if (n <= 0) break;
                so.write(buf, 0, n);
                so.flush();
                need -= n;
            }
            InputStream si = s.getInputStream();
            int n;
            while ((n = si.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } finally {
            closeQuietly(s);
        }
        return null;
    }

    private static void sendError(OutputStream out, String code, String body) throws IOException {
        byte[] b = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        String h = "HTTP/1.1 " + code + "\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.write(b);
        out.flush();
    }

    private static String[] splitHostPort(String s, int defPort) {
        s = s == null ? "" : s.trim();
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end > 0) {
                String h = s.substring(1, end);
                String tail = s.substring(end + 1);
                if (tail.startsWith(":")) return new String[]{h, tail.substring(1)};
                return new String[]{h, String.valueOf(defPort)};
            }
        }
        int c = s.lastIndexOf(':');
        if (c > 0 && s.indexOf(':') == c) {
            String p = s.substring(c + 1);
            boolean digits = !p.isEmpty();
            for (int i = 0; i < p.length(); i++) if (!Character.isDigit(p.charAt(i))) digits = false;
            if (digits) return new String[]{s.substring(0, c), p};
        }
        return new String[]{s, String.valueOf(defPort)};
    }

    private static Socket connect(String host, int port) throws IOException {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            closeQuietly(s);
            throw e;
        }
        return s;
    }

    // ------------------------------------------------------------------ relay
    private static void relay(Socket c, Socket s, InputStream clientIn, boolean split) throws IOException {
        CountDownLatch latch = new CountDownLatch(2);
        Thread t1 = pump(clientIn, s, latch, split);
        Thread t2 = pump(s.getInputStream(), c, latch, false);
        t1.start();
        t2.start();
        try {
            latch.await();
        } catch (InterruptedException ignored) {
        }
    }

    private static Thread pump(final InputStream in, final Socket to, final CountDownLatch latch, final boolean splitFirst) {
        Thread t = new Thread(() -> {
            try {
                OutputStream out = to.getOutputStream();
                byte[] buf = new byte[16384];
                boolean first = true;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (first && splitFirst && n > TLS_SPLIT && buf[0] == 0x16) {
                        // send the first bytes of ClientHello alone, then the rest
                        out.write(buf, 0, TLS_SPLIT);
                        out.flush();
                        try {
                            Thread.sleep(TLS_PAUSE_MS);
                        } catch (InterruptedException ignored) {
                        }
                        out.write(buf, TLS_SPLIT, n - TLS_SPLIT);
                        out.flush();
                    } else {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                    first = false;
                }
            } catch (IOException ignored) {
            } finally {
                try {
                    to.shutdownOutput();
                } catch (IOException ignored) {
                }
                latch.countDown();
            }
        }, "proxy-pump");
        t.setDaemon(true);
        return t;
    }

    // ------------------------------------------------------------------ utils
    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] b = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(b, off, len - off);
            if (n < 0) throw new IOException("EOF");
            off += n;
        }
        return b;
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    /** Primary site-local IPv4 (wlan preferred), or null. */
    static String lanIp() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || !a.isSiteLocalAddress()) continue;
                    String ip = a.getHostAddress();
                    String name = ni.getName() == null ? "" : ni.getName();
                    if (name.startsWith("wlan") || name.startsWith("wifi") || name.startsWith("ap") || name.startsWith("swlan")) {
                        return ip;
                    }
                    if (fallback == null) fallback = ip;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
