package com.exemplo.gravajoga;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    TextView st;
    int capTok = 0;
    final Shizuku.OnRequestPermissionResultListener lis = (code, res) -> runOnUiThread(this::refresh);

    TextView tv(String s, LinearLayout l) {
        TextView t = new TextView(this);
        t.setTextSize(15);
        t.setText(s);
        t.setPadding(0, 8, 0, 8);
        l.addView(t);
        return t;
    }

    Button bt(String s, LinearLayout l, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(c);
        l.addView(b);
        return b;
    }

    boolean shizukuOk() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    // texto do botao de uma tecla: nome da acao + tecla atual
    void label(Button b, int i) {
        int code = getSharedPreferences("c", 0).getInt("k_" + Keys.ACTIONS[i], -1);
        b.setText(Keys.LABELS[i] + ": " + Keys.keyName(code));
    }

    // espera 10 s pela proxima tecla apertada (teclado, volume, controle) e guarda
    void capture(final Button b, final int i) {
        if (!shizukuOk()) {
            Toast.makeText(this, "Falta o Shizuku (passo 1)", Toast.LENGTH_LONG).show();
            return;
        }
        final int tok = ++capTok;
        b.setText("Aperte a tecla agora... (10 s)");
        String touchDev = getSharedPreferences("c", 0).getString("dev", null);
        Keys.start(touchDev, code -> runOnUiThread(() -> {
            if (tok != capTok) return;
            capTok++;
            Keys.stop();
            getSharedPreferences("c", 0).edit().putInt("k_" + Keys.ACTIONS[i], code).apply();
            label(b, i);
            Toast.makeText(this, "Tecla definida: " + Keys.keyName(code) + ". Aperte o passo 4 de novo para valer.", Toast.LENGTH_LONG).show();
        }));
        b.postDelayed(() -> {
            if (tok == capTok) {
                capTok++;
                Keys.stop();
                label(b, i);
            }
        }, 10000);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shizuku.addRequestPermissionResultListener(lis);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);

        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(48, 96, 48, 48);
        sv.addView(l);

        tv("Grava Joga: grava seus toques no jogo e refaz igual.", l);
        tv("Antes: instale o app Shizuku e inicie ele (depuração sem fio).", l);
        tv("Na fase: aperte ●, volte pro jogo (3 s), jogue e aperte ■.", l);
        tv("Para refazer: no começo da fase aperte ▶ e não toque na tela.", l);
        tv("Dica: arraste o painel para um canto que você não usa no jogo.", l);
        st = tv("", l);

        bt("1. Permitir o Shizuku", l, v -> {
            try {
                if (!Shizuku.pingBinder()) {
                    Toast.makeText(this, "Abra o app Shizuku e inicie ele primeiro", Toast.LENGTH_LONG).show();
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "Shizuku já está permitido", Toast.LENGTH_SHORT).show();
                } else {
                    Shizuku.requestPermission(1);
                }
            } catch (Exception e) {
                Toast.makeText(this, "Erro: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        bt("2. Permitir painel flutuante", l, v ->
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));

        bt("3. Detectar a tela de toque", l, v -> {
            if (!shizukuOk()) {
                Toast.makeText(this, "Falta o Shizuku (passo 1)", Toast.LENGTH_LONG).show();
                return;
            }
            new Thread(this::detect).start();
        });

        bt("4. Abrir painel flutuante", l, v -> {
            SharedPreferences sp = getSharedPreferences("c", 0);
            if (!shizukuOk()) {
                Toast.makeText(this, "Falta o Shizuku (passo 1)", Toast.LENGTH_LONG).show();
            } else if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Falta permitir o painel (passo 2)", Toast.LENGTH_LONG).show();
            } else if (sp.getString("dev", null) == null) {
                Toast.makeText(this, "Falta detectar a tela de toque (passo 3)", Toast.LENGTH_LONG).show();
            } else {
                Keys.stop();
                startForegroundService(new Intent(this, PainelService.class));
                moveTaskToBack(true);
            }
        });

        tv("Teclas (teclado de PC, volume, botões de controle):", l);
        tv("Toque num botão e aperte a tecla. Segure o botão para apagar. Depois aperte o passo 4.", l);
        for (int i = 0; i < Keys.ACTIONS.length; i++) {
            final int idx = i;
            final String act = Keys.ACTIONS[i];
            final Button kb = bt("", l, null);
            label(kb, idx);
            kb.setOnClickListener(v -> capture(kb, idx));
            kb.setOnLongClickListener(v -> {
                getSharedPreferences("c", 0).edit().remove("k_" + act).apply();
                label(kb, idx);
                return true;
            });
        }

        setContentView(sv);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(lis);
        super.onDestroy();
    }

    void refresh() {
        SharedPreferences sp = getSharedPreferences("c", 0);
        String sep = System.lineSeparator();
        String z;
        try {
            if (!Shizuku.pingBinder()) z = "Shizuku: NÃO está rodando";
            else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) z = "Shizuku: rodando, falta permitir";
            else z = "Shizuku: OK";
        } catch (Exception e) {
            z = "Shizuku: indisponível";
        }
        String dev = sp.getString("dev", null);
        st.setText(z + sep
            + "Painel flutuante: " + (Settings.canDrawOverlays(this) ? "OK" : "falta permitir") + sep
            + "Tela de toque: " + (dev == null ? "não detectada" : sp.getString("devname", "") + " (" + dev + ")"));
    }

    void detect() {
        String msg;
        try {
            Process p = Recorder.sh("getevent -p");
            InputStream in = p.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            String out = o.toString("UTF-8");
            String bestPath = null, bestName = "";
            boolean bestDirect = false;
            for (String blk : out.split("add device ")) {
                int i = blk.indexOf("/dev/input/");
                if (i < 0) continue;
                int j = i;
                while (j < blk.length() && !Character.isWhitespace(blk.charAt(j))) j++;
                String path = blk.substring(i, j);
                String z = blk.replace(" ", "");
                if (!(z.contains("0035:value") && z.contains("0036:value"))) continue;
                boolean direct = blk.contains("INPUT_PROP_DIRECT");
                if (bestPath == null || (direct && !bestDirect)) {
                    bestPath = path;
                    bestDirect = direct;
                    String nm = "";
                    int q = blk.indexOf("name:");
                    if (q >= 0) {
                        int a = blk.indexOf('"', q);
                        int c = blk.indexOf('"', a + 1);
                        if (a >= 0 && c > a) nm = blk.substring(a + 1, c);
                    }
                    bestName = nm;
                }
            }
            if (bestPath == null) {
                msg = "Não achei a tela de toque.";
            } else {
                getSharedPreferences("c", 0).edit().putString("dev", bestPath).putString("devname", bestName).apply();
                msg = "Tela de toque: " + bestName + " (" + bestPath + ")";
            }
        } catch (Exception e) {
            msg = "Erro: " + e.getMessage();
        }
        final String m = msg;
        runOnUiThread(() -> {
            Toast.makeText(this, m, Toast.LENGTH_LONG).show();
            refresh();
        });
    }
}
