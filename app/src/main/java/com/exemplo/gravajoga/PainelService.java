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
    Button bSlot, bLoop;
    WindowManager.LayoutParams lp;
    SharedPreferences sp;
    Handler h = new Handler(Looper.getMainLooper());
    int slot = 1;
    int token = 0;
    boolean counting = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int f, int id) {
        sp = getSharedPreferences("c", 0);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("g", "Grava Joga", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "g")
            .setContentTitle("Grava Joga ativo")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build();
        startForeground(1, n);
        if (panel == null) build();
        refreshKeys();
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

    // espera o refazer anterior terminar; se travar, destrava a força
    void whenIdle(final int tries, final Runnable r) {
        if (Recorder.state == 0) { r.run(); return; }
        if (tries <= 0) { Recorder.state = 0; r.run(); return; }
        h.postDelayed(() -> whenIdle(tries - 1, r), 150);
    }

    // a preparacao (shell, InputManager, arquivo) roda durante a contagem
    void startPlay() {
        if (!Recorder.file(slot).exists()) {
            status.setText("Fase " + slot + " está vazia. Grave primeiro (●).");
            return;
        }
        token++;
        final int tok = token;
        final int s = slot;
        Recorder.setScreen(wm.getDefaultDisplay());
        Recorder.armPlay(s);
        countdown(3, tok, () -> Recorder.beginPlay());
    }

    void key(final int code) {
        new Thread(() -> {
            try { Recorder.key(code); } catch (Throwable t) { Recorder.say("Erro: " + Recorder.msgOf(t)); }
        }).start();
    }

    // ---------- acoes (usadas pelos botoes E pelas teclas) ----------
    void actSlot() {
        if (busy()) return;
        slot = slot % 5 + 1;
        sp.edit().putInt("slot", slot).apply();
        bSlot.setText("F" + slot);
        status.setText("Fase " + slot + (Recorder.file(slot).exists() ? ": tem gravação" : ": vazia"));
    }

    // ●: o leitor de toques liga já no começo da contagem; o tempo só começa a contar no fim dela
    void actRec() {
        if (busy()) return;
        final String dev = sp.getString("dev", null);
        if (dev == null) { status.setText("Abra o app e detecte a tela de toque primeiro."); return; }
        token++;
        final int tok = token;
        final int s = slot;
        Recorder.armRec(s, dev);
        countdown(3, tok, () -> Recorder.beginRec(s));
    }

    // ▶ sempre funciona: se já está refazendo, para e recomeça do início
    void actPlay() {
        if (Recorder.state == 1) {
            status.setText("Pare a gravação primeiro (■).");
        } else if (Recorder.state == 2) {
            token++;
            counting = false;
            Recorder.stopPlay();
            status.setText("Reiniciando...");
            whenIdle(20, this::startPlay);
        } else {
            startPlay();
        }
    }

    void actLoop() {
        Recorder.loop = !Recorder.loop;
        bLoop.setText(Recorder.loop ? "↻✓" : "↻");
        status.setText(Recorder.loop ? "Repetir sozinho: LIGADO" : "Repetir sozinho: desligado");
    }

    // fromKey: parou por tecla, entao nao há toque no botão ■ para cortar do fim da gravação
    void actStop(boolean fromKey) {
        token++;
        counting = false;
        if (Recorder.state == 1) {
            Recorder.skipTrim = fromKey;
            Recorder.stopRec();
            // se a gravação travar ao parar, libera depois de 3 s
            h.postDelayed(() -> {
                if (Recorder.state == 1) { Recorder.state = 0; status.setText("Gravação encerrada."); }
            }, 3000);
        } else if (Recorder.state == 2) {
            Recorder.stopPlay();
        } else {
            status.setText("Parado.");
        }
    }

    void actNotif() {
        new Thread(() -> {
            try { Recorder.run("cmd statusbar expand-notifications"); } catch (Throwable t) { Recorder.say("Erro: " + Recorder.msgOf(t)); }
        }).start();
    }

    void doAction(String a, boolean fromKey) {
        switch (a) {
            case "rec": actRec(); break;
            case "stop": actStop(fromKey); break;
            case "play": actPlay(); break;
            case "loop": actLoop(); break;
            case "slot": actSlot(); break;
            case "home": key(3); break;
            case "back": key(4); break;
            case "recents": key(187); break;
            case "notif": actNotif(); break;
            default: break;
        }
    }

    // ---------- teclas configuradas ----------
    void onKey(int code) {
        if (panel == null) return;
        for (String a : Keys.ACTIONS) {
            if (sp.getInt("k_" + a, -1) == code) {
                doAction(a, true);
                return;
            }
        }
    }

    // so liga o leitor de teclas se existir alguma tecla configurada
    void refreshKeys() {
        Keys.stop();
        boolean any = false;
        for (String a : Keys.ACTIONS) {
            if (sp.getInt("k_" + a, -1) != -1) any = true;
        }
        if (any) Keys.start(sp.getString("dev", null), code -> h.post(() -> onKey(code)));
    }

    void build() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        Recorder.dir = getFilesDir();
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
        bLoop = btn("↻");
        Button bX = btn("✕");
        LinearLayout row = new LinearLayout(this);
        row.addView(bSlot);
        row.addView(bRec);
        row.addView(bStop);
        row.addView(bPlay);
        row.addView(bLoop);
        row.addView(bX);

        Button bHome = btn("⌂");
        Button bBack = btn("◁");
        Button bRecents = btn("▢");
        Button bNotif = btn("⌄");
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(bHome);
        row2.addView(bBack);
        row2.addView(bRecents);
        row2.addView(bNotif);

        panel.addView(status);
        panel.addView(row);
        panel.addView(row2);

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

        bSlot.setOnClickListener(v -> actSlot());
        bRec.setOnClickListener(v -> actRec());
        bStop.setOnClickListener(v -> actStop(false));
        bPlay.setOnClickListener(v -> actPlay());
        bLoop.setOnClickListener(v -> actLoop());
        bHome.setOnClickListener(v -> key(3));
        bBack.setOnClickListener(v -> key(4));
        bRecents.setOnClickListener(v -> key(187));
        bNotif.setOnClickListener(v -> actNotif());
        bX.setOnClickListener(v -> stopSelf());
    }

    @Override public void onDestroy() {
        token++;
        Keys.stop();
        if (Recorder.state == 1) Recorder.stopRec();
        if (Recorder.state == 2) Recorder.stopPlay();
        Recorder.listener = null;
        try { if (panel != null) wm.removeView(panel); } catch (Exception ignored) {}
        panel = null;
        super.onDestroy();
    }
}
