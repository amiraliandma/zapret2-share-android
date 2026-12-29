package com.zapret.share;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

/** Rootless: one button that starts/stops a LAN proxy (SOCKS5 + HTTP) on 0.0.0.0:10808. */
public class MainActivity extends Activity {
    static final int PORT = 10808;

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
            String err = null;
            if (wantStop) {
                stopProxy();
            } else {
                try {
                    ProxyServer p = new ProxyServer(PORT);
                    p.start();
                    proxy = p;
                    running = true;
                } catch (Throwable t) {
                    err = "پورت " + PORT + " باز نشد: " + (t.getMessage() != null ? t.getMessage() : t.toString());
                }
            }
            final String e2 = err;
            ui.post(() -> {
                busy = false;
                if (e2 != null) {
                    running = false;
                    show(getString(R.string.connect), "", e2, true);
                    Toast.makeText(this, e2, Toast.LENGTH_LONG).show();
                } else if (running) {
                    String ip = ProxyServer.lanIp();
                    show(getString(R.string.disconnect), (ip == null ? "<IP>" : ip) + ":" + PORT, "SOCKS5 / HTTP", true);
                } else {
                    show(getString(R.string.connect), "", "", true);
                }
            });
        }, "ctrl").start();
    }

    private void stopProxy() {
        ProxyServer p = proxy;
        proxy = null;
        if (p != null) p.stop();
        running = false;
    }

    private void show(String btnText, String addrText, String statusText, boolean enabled) {
        btn.setText(btnText);
        addr.setText(addrText);
        addr.setVisibility(addrText.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(statusText);
        btn.setEnabled(enabled);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (running || proxy != null) {
            new Thread(this::stopProxy, "stop").start();
        }
    }
}
