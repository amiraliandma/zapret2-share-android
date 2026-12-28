package com.zapret.share;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    static final int PORT = 10808;
    static final String[] ASSETS = {
            "nfqws2", "nfqws2.args", "start.sh", "stop.sh",
            "lua/zapret-lib.lua", "lua/zapret-antidpi.lua",
            "files/list-youtube.txt", "files/quic_initial_www_google_com.bin",
    };

    private Button btn;
    private TextView addr;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean busy = false;
    private ProxyServer proxy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        btn = findViewById(R.id.btn);
        addr = findViewById(R.id.addr);
        status = findViewById(R.id.status);
        btn.setOnClickListener(v -> onClick());
    }

    private void onClick() {
        if (busy) return;
        busy = true;
        final boolean wantStop = running;
        show(wantStop ? getString(R.string.disconnecting) : getString(R.string.connecting), "", "", false);
        new Thread(() -> {
            String error = null;
            try {
                if (wantStop) {
                    doStop();
                } else {
                    error = doStart();
                    if (error != null) doStop();
                }
            } catch (Throwable t) {
                error = String.valueOf(t.getMessage() != null ? t.getMessage() : t.toString());
                try {
                    doStop();
                } catch (Throwable ignored) {
                }
            }
            final String err = error;
            ui.post(() -> {
                busy = false;
                if (err == null) {
                    if (running) {
                        String ip = ProxyServer.lanIp();
                        String text = ip == null ? ("<IP>:" + PORT) : (ip + ":" + PORT);
                        show(getString(R.string.disconnect), text, "SOCKS5 / HTTP proxy", true);
                    } else {
                        show(getString(R.string.connect), "", "", true);
                    }
                } else {
                    running = false;
                    show(getString(R.string.connect), "", err, true);
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                }
            });
        }, "ctrl").start();
    }

    private void show(String btnText, String addrText, String statusText, boolean enabled) {
        btn.setText(btnText);
        addr.setText(addrText);
        addr.setVisibility(addrText.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(statusText);
        btn.setEnabled(enabled);
    }

    /** Returns null on success or an error message. */
    private String doStart() throws Exception {
        // 1. extract bundled files to app storage
        File base = new File(getFilesDir(), "zapret2");
        for (String name : ASSETS) {
            File dst = new File(base, name);
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("mkdir " + parent);
            try (InputStream in = getAssets().open(name); OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }

        // 2. root check (first call may show the su prompt)
        Root.Result r = Root.sh("id", 90);
        if (r.code != 0 || !r.out.contains("uid=0")) {
            return "دسترسی روت داده نشد";
        }

        // 3. push to /data/local/tmp/zapret2 and start nfqws2 + iptables rules
        StringBuilder script = new StringBuilder();
        script.append("D=").append(Root.DIR).append("\n");
        script.append("rm -rf \"$D\" && mkdir -p \"$D/lua\" \"$D/files\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/nfqws2' \"$D/nfqws2\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/nfqws2.args' \"$D/nfqws2.args\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/start.sh' \"$D/start.sh\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/stop.sh' \"$D/stop.sh\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/lua/.' \"$D/lua/\" || exit 1\n");
        script.append("cp -f '").append(base.getAbsolutePath()).append("/files/.' \"$D/files/\" || exit 1\n");
        script.append("chmod 755 \"$D/nfqws2\"\n");
        r = Root.sh(script.toString(), 30);
        if (r.code != 0) return "خطا در کپی فایل‌ها: " + tail(r.out);

        r = Root.sh("sh " + Root.DIR + "/start.sh", 40);
        if (!r.out.contains("OK ")) {
            return "nfqws2 اجرا نشد: " + tail(r.out);
        }

        // 4. local proxy (SOCKS5 + HTTP) on 0.0.0.0:10808
        ProxyServer p = new ProxyServer(PORT);
        try {
            p.start();
        } catch (IOException e) {
            return "پورت " + PORT + " باز نشد: " + e.getMessage();
        }
        proxy = p;
        running = true;
        return null;
    }

    private void doStop() throws Exception {
        ProxyServer p = proxy;
        proxy = null;
        if (p != null) p.stop();
        Root.sh("sh " + Root.DIR + "/stop.sh", 20);
        running = false;
    }

    private static String tail(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 400 ? s.substring(s.length() - 400) : s;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (running || proxy != null) {
            new Thread(() -> {
                try {
                    doStop();
                } catch (Throwable ignored) {
                }
            }).start();
        }
    }
}
