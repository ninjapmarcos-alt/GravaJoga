package com.exemplo.gravajoga;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class PainelService extends Service {
    WindowManager wm;
    LinearLayout panel;
    TextView status;
    Button bSlot;
    WindowManager.LayoutParams lp;
    Handler h = new Handler(Looper.getMainLooper());
    int slot = 1;
    int token = 0;
    boolean counting = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int f, int id) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("g", "Grava Joga", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "g")
            .setContentTitle("Grava Joga ativo")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build();
        startForeground(1, n);
        if (panel == null) build();
        return START_NOT_STICKY;
    }

    Button btn(String t) {
        Button b = new Button(this);
        b.setText(t);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(24, 0, 24, 0);
        return b;
    }

    boolean busy() { return counting || Recorder.state != 0; }

    void countdown(final int n, final int tok, final Runnable go) {
        if (tok != token) return;
        if (n == 0) { counting = false; go.run(); return; }
        counting = true;
        status.setText("Começa em " + n + "... volte ao jogo!");
        h.postDelayed(() -> countdown(n - 1, tok, go), 1000);
    }

    void build() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        Recorder.dir = getFilesDir();
        final SharedPreferences sp = getSharedPreferences("c", 0);
        slot = sp.getInt("slot", 1);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(215, 20, 20, 20));
        panel.setPadding(10, 10, 10, 10);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(12);
        status.setMaxWidth(560);
        status.setText("Fase " + slot + (Recorder.file(slot).exists() ? ": tem gravação" : ": vazia") + ". Arraste este texto para mover.");
        status.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    dx = e.getRawX() - lp.x; dy = e.getRawY() - lp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    lp.x = (int) (e.getRawX() - dx); lp.y = (int) (e.getRawY() - dy);
                    wm.updateViewLayout(panel, lp);
                }
                return true;
            }
        });

        bSlot = btn("F" + slot);
        Button bRec = btn("●");
        Button bStop = btn("■");
        Button bPlay = btn("▶");
        Button bX = btn("✕");
        LinearLayout row = new LinearLayout(this);
        row.addView(bSlot);
        row.addView(bRec);
        row.addView(bStop);
        row.addView(bPlay);
        row.addView(bX);
        panel.addView(status);
        panel.addView(row);

        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 20;
        lp.y = 120;
        wm.addView(panel, lp);

        Recorder.listener = s -> h.post(() -> { if (status != null) status.setText(s); });

        bSlot.setOnClickListener(v -> {
            if (busy()) return;
            slot = slot % 5 + 1;
            sp.edit().putInt("slot", slot).apply();
            bSlot.setText("F" + slot);
            status.setText("Fase " + slot + (Recorder.file(slot).exists() ? ": tem gravação" : ": vazia"));
        });

        bRec.setOnClickListener(v -> {
            if (busy()) return;
            final String dev = sp.getString("dev", null);
            if (dev == null) { status.setText("Abra o app e detecte a tela de toque primeiro."); return; }
            token++;
            final int tok = token;
            final int s = slot;
            countdown(3, tok, () -> Recorder.startRec(s, dev));
        });

        bPlay.setOnClickListener(v -> {
            if (busy()) return;
            if (!Recorder.file(slot).exists()) { status.setText("Fase " + slot + " está vazia. Grave primeiro (●)."); return; }
            token++;
            final int tok = token;
            final int s = slot;
            countdown(3, tok, () -> {
                Recorder.setScreen(wm.getDefaultDisplay());
                Recorder.play(s);
            });
        });

        bStop.setOnClickListener(v -> {
            token++;
            counting = false;
            if (Recorder.state == 1) Recorder.stopRec();
            else if (Recorder.state == 2) Recorder.stopPlay();
            else status.setText("Parado.");
        });

        bX.setOnClickListener(v -> stopSelf());
    }

    @Override public void onDestroy() {
        token++;
        if (Recorder.state == 1) Recorder.stopRec();
        if (Recorder.state == 2) Recorder.stopPlay();
        Recorder.listener = null;
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) {}
        panel = null;
        super.onDestroy();
    }
}
