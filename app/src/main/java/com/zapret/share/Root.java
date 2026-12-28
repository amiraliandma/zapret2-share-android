package com.zapret.share;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/** Minimal "su -c <script>" runner. */
final class Root {
    static final String DIR = "/data/local/tmp/zapret2";

    static final class Result {
        int code;
        String out;
    }

    static Result sh(String script, int timeoutSec) throws IOException, InterruptedException {
        Process p = new ProcessBuilder("su", "-c", script).redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }
        final StringBuilder sb = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                char[] buf = new char[1024];
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            } catch (IOException ignored) {
            }
        });
        reader.setDaemon(true);
        reader.start();
        boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!done) p.destroyForcibly();
        reader.join(2000);
        Result res = new Result();
        res.code = done ? p.exitValue() : -1;
        res.out = sb.toString();
        return res;
    }
}
