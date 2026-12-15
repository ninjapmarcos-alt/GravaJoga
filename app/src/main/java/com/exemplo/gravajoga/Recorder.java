package com.exemplo.gravajoga;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import org.lsposed.hiddenapibypass.HiddenApiBypass;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

// GRAVA os eventos brutos da tela de toque (leitura via Shizuku)
// e REFAZ injetando MotionEvents pelo InputManager (multitoque) via Shizuku.
// Tudo que e lento (abrir o shell, achar o InputManager, ler o arquivo) acontece
// durante a contagem de 3 s, para a gravacao/refacao comecar sem atraso.
public class Recorder {
    static boolean is64 = android.os.Process.is64Bit();
    static volatile int state = 0;           // 0 parado, 1 gravando (ou preparando), 2 refazendo (ou preparando)
    static volatile boolean stopFlag = false;
    static volatile boolean loop = false;    // repetir sozinho ao terminar
    static volatile boolean skipTrim = false; // parou por tecla: nao precisa cortar o ultimo toque
    static volatile boolean recGo = false;   // a contagem acabou: pode gravar
    static volatile boolean playGo = false;  // a contagem acabou: pode refazer
    static volatile long recT0 = 0, playT0 = 0;
    static Process proc;
    static InputStream recIn;
    static File dir;
    static Listener listener;

    // medidor de atraso do refazer (em microssegundos)
    static long nFr = 0, sumLateUs = 0, firstLateUs = 0;
    static boolean firstSet = false;

    // tela (para converter coordenadas do sensor em pixels)
    static int sw = 0, sh = 0, rot = 0, maxX = 0, maxY = 0;

    // injecao
    static Object imgr;
    static Method inj;
    static int devId = 0;
    static boolean[] act = new boolean[10];
    static int[] rx = new int[10], ry = new int[10];
    static int curSlot = 0;
    static long downTime = 0;

    interface Listener { void msg(String s); }

    static void say(String s) {
        Listener l = listener;
        if (l != null) l.msg(s);
    }

    static File file(int slot) { return new File(dir, "rec_" + slot + ".txt"); }

    static int rec() { return is64 ? 24 : 16; }

    static String ms(long us) { return String.format(Locale.US, "%.1f", us / 1000.0); }

    static void prio() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Throwable ignored) {}
    }

    static String msgOf(Throwable t) {
        while (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    // roda um comando no shell com permissao do Shizuku
    static Process sh(String cmd) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", cmd}, null, null});
    }

    static String run(String cmd) throws Exception {
        Process p = sh(cmd);
        InputStream in = p.getInputStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        p.destroy();
        return o.toString("UTF-8");
    }

    // pergunta ao proprio shell se ele e 32 ou 64 bits
    static void detectBits() {
        try {
            String l = run("getconf LONG_BIT").trim();
            if (l.equals("64")) is64 = true;
            else if (l.equals("32")) is64 = false;
        } catch (Exception ignored) {}
    }

    static boolean readFully(InputStream in, byte[] b) throws IOException {
        int o = 0;
        while (o < b.length) {
            int n = in.read(b, o, b.length - o);
            if (n < 0) return false;
            o += n;
        }
        return true;
    }

    static String errText(Process p) {
        try {
            InputStream e = p.getErrorStream();
            byte[] x = new byte[200];
            int n = e.read(x);
            return n > 0 ? new String(x, 0, n) : "";
        } catch (Exception ex) {
            return "";
        }
    }

    // ---------- GRAVAR ----------
    // Liga o leitor de toques JA no começo da contagem; so guarda o que chega depois de beginRec().
    static void armRec(final int slot, final String dev) {
        if (state != 0) return;
        state = 1;
        stopFlag = false;
        recGo = false;
        skipTrim = false;
        new Thread(() -> {
            prio();
            ArrayList<long[]> ev = new ArrayList<>();
            long leadMs = 0;
            String err = "";
            try {
                detectBits();
                proc = sh("cat " + dev);
                InputStream in = proc.getInputStream();
                recIn = in;
                byte[] b = new byte[rec()];
                long first = -1;
                while (readFully(in, b)) {
                    long arrive = System.nanoTime();
                    if (!recGo) continue;
                    ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                    long sec = is64 ? bb.getLong() : bb.getInt();
                    long usec = is64 ? bb.getLong() : bb.getInt();
                    int type = bb.getShort() & 0xffff;
                    int code = bb.getShort() & 0xffff;
                    int val = bb.getInt();
                    long ts = sec * 1000000L + usec;
                    if (first < 0) {
                        first = ts;
                        leadMs = Math.max(0, (arrive - recT0) / 1000000L);
                    }
                    ev.add(new long[]{ts - first, type, code, val});
                }
                if (ev.isEmpty() && !stopFlag) err = errText(proc);
            } catch (Exception e) {
                if (!stopFlag) err = String.valueOf(e.getMessage());
            }
            state = 0;
            if (!err.isEmpty()) { say("Erro: " + err); return; }
            if (!skipTrim) trim(ev);
            if (ev.isEmpty()) { say("Nada foi gravado. Toque na tela do jogo durante a gravação."); return; }
            try {
                save(slot, dev, leadMs, ev);
                say("Fase " + slot + " salva (" + ev.size() + " eventos). Aperte ▶ no início da fase.");
            } catch (Exception e) {
                say("Erro ao salvar: " + e.getMessage());
            }
        }).start();
    }

    // a contagem acabou: o tempo da gravacao comeca a contar agora
    static void beginRec(int slot) {
        recT0 = System.nanoTime();
        recGo = true;
        say("Gravando a fase " + slot + "... jogue! Aperte ■ para parar.");
    }

    static void stopRec() {
        stopFlag = true;
        new Thread(() -> {
            try { if (recIn != null) recIn.close(); } catch (Exception ignored) {}
            try { if (proc != null) proc.destroy(); } catch (Exception ignored) {}
        }).start();
    }

    static void stopPlay() { stopFlag = true; }

    // remove o toque no botao ■ (ultimo dedo que encostou na tela)
    static void trim(ArrayList<long[]> ev) {
        int last = -1;
        for (int i = 0; i < ev.size(); i++) {
            long[] e = ev.get(i);
            if (e[1] == 3 && e[2] == 0x39 && e[3] != -1) last = i;
        }
        if (last < 0) return;
        int cut = last;
        while (cut > 0) {
            long[] p = ev.get(cut - 1);
            if (p[1] == 0 && p[2] == 0) break;
            cut--;
        }
        while (ev.size() > cut) ev.remove(ev.size() - 1);
    }

    static void save(int slot, String dev, long lead, List<long[]> ev) throws IOException {
        BufferedWriter w = new BufferedWriter(new FileWriter(file(slot)));
        w.write("lead " + lead);
        w.newLine();
        w.write("dev " + dev);
        w.newLine();
        for (long[] e : ev) {
            w.write(e[0] + " " + e[1] + " " + e[2] + " " + e[3]);
            w.newLine();
        }
        w.close();
    }

    // ---------- INJECAO pelo InputManager ----------
    static void setScreen(Display d) {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        d.getRealMetrics(dm);
        sw = dm.widthPixels;
        sh = dm.heightPixels;
        rot = d.getRotation();
    }

    static int parseMax(String z, String key) {
        int i = z.indexOf(key);
        if (i < 0) return 0;
        int m = z.indexOf("max", i);
        if (m < 0) return 0;
        int j = m + 3, k = j;
        while (k < z.length() && Character.isDigit(z.charAt(k))) k++;
        try { return Integer.parseInt(z.substring(j, k)); } catch (Exception e) { return 0; }
    }

    static void loadMax(String dev) throws Exception {
        String z = run("getevent -p " + dev).replace(" ", "");
        maxX = parseMax(z, "0035:value");
        maxY = parseMax(z, "0036:value");
        if (maxX <= 0 || maxY <= 0) throw new Exception("nao achei o tamanho da tela de toque");
    }

    static void initInject() throws Exception {
        if (imgr != null) return;
        try { HiddenApiBypass.addHiddenApiExemptions("L"); } catch (Throwable ignored) {}
        IBinder b = new ShizukuBinderWrapper(SystemServiceHelper.getSystemService("input"));
        Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
        Object o = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        Method found = null;
        for (Method m : Class.forName("android.hardware.input.IInputManager").getMethods()) {
            if (m.getName().equals("injectInputEvent") && m.getParameterTypes().length == 2) found = m;
        }
        if (found == null) throw new Exception("injectInputEvent nao encontrado");
        inj = found;
        imgr = o;
        devId = 0;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && (d.getSources() & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) {
                devId = id;
                break;
            }
        }
    }

    // aperta uma tecla do sistema (3 = Inicio, 4 = Voltar, 187 = Recentes)
    static void key(int code) throws Exception {
        try {
            initInject();
            long now = SystemClock.uptimeMillis();
            int[] acts = {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP};
            for (int a : acts) {
                KeyEvent ev = new KeyEvent(now, SystemClock.uptimeMillis(), a, code, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
                inj.invoke(imgr, ev, 0);
            }
        } catch (Exception e) {
            imgr = null;
            inj = null;
            throw e;
        }
    }

    // converte a posicao do sensor (0..max) em pixels da tela na rotacao atual
    static float[] map(int x, int y) {
        float nx = x / (float) Math.max(1, maxX);
        float ny = y / (float) Math.max(1, maxY);
        boolean even = (rot == 0 || rot == 2);
        int wn = even ? sw : sh;
        int hn = even ? sh : sw;
        float px = nx * wn, py = ny * hn;
        switch (rot) {
            case 1: return new float[]{py, wn - px};
            case 2: return new float[]{wn - px, hn - py};
            case 3: return new float[]{hn - py, px};
            default: return new float[]{px, py};
        }
    }

    // kind: 0 = dedo desce, 1 = dedo sobe, 2 = mover
    static void send(int kind, int slot) throws Exception {
        int n = 0, idx = 0;
        for (int i = 0; i < 10; i++) {
            if (act[i]) { if (i == slot) idx = n; n++; }
        }
        if (n == 0) return;
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] pc = new MotionEvent.PointerCoords[n];
        int k = 0;
        for (int i = 0; i < 10; i++) {
            if (!act[i]) continue;
            pp[k] = new MotionEvent.PointerProperties();
            pp[k].id = i;
            pp[k].toolType = MotionEvent.TOOL_TYPE_FINGER;
            pc[k] = new MotionEvent.PointerCoords();
            float[] xy = map(rx[i], ry[i]);
            pc[k].x = xy[0];
            pc[k].y = xy[1];
            pc[k].pressure = 1f;
            pc[k].size = 1f;
            k++;
        }
        int action;
        if (kind == 2) action = MotionEvent.ACTION_MOVE;
        else if (kind == 0) action = n == 1 ? MotionEvent.ACTION_DOWN : (MotionEvent.ACTION_POINTER_DOWN | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        else action = n == 1 ? MotionEvent.ACTION_UP : (MotionEvent.ACTION_POINTER_UP | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        long now = SystemClock.uptimeMillis();
        if (kind == 0 && n == 1) downTime = now;
        MotionEvent ev = MotionEvent.obtain(downTime, now, action, n, pp, pc, 0, 0, 1f, 1f, devId, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        inj.invoke(imgr, ev, 0);
        ev.recycle();
    }

    // um quadro de eventos brutos (ate o SYN) vira DOWN / UP / MOVE
    static void injectFrame(List<long[]> fr) throws Exception {
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        boolean moved = false;
        for (long[] e : fr) {
            int type = (int) e[1], code = (int) e[2], val = (int) e[3];
            if (type != 3) continue;
            if (code == 0x2f) {
                curSlot = Math.max(0, Math.min(9, val));
            } else if (code == 0x39) {
                if (val == -1) {
                    if (act[curSlot] && !ends.contains(curSlot)) ends.add(curSlot);
                } else {
                    if (!act[curSlot] && !starts.contains(curSlot)) starts.add(curSlot);
                }
            } else if (code == 0x35) {
                rx[curSlot] = val;
                moved = true;
            } else if (code == 0x36) {
                ry[curSlot] = val;
                moved = true;
            }
        }
        for (int s : ends) {
            send(1, s);
            act[s] = false;
        }
        for (int s : starts) {
            act[s] = true;
            send(0, s);
        }
        if (starts.isEmpty() && ends.isEmpty() && moved) send(2, -1);
    }

    // espera ate o instante t: dorme enquanto falta bastante, depois fica em loop curto (precisao)
    static void waitUntil(long t) {
        long d;
        while ((d = t - System.nanoTime()) > 0) {
            if (stopFlag) return;
            if (d > 3000000L) LockSupport.parkNanos(d - 2000000L);
            else Thread.yield();
        }
    }

    static void liftAll() throws Exception {
        for (int i = 0; i < 10; i++) {
            if (act[i]) { send(1, i); act[i] = false; }
        }
    }

    // refaz a gravacao uma vez; mede o atraso de cada quadro
    static void playOnce(List<long[]> ev, long lead, long base) throws Exception {
        Arrays.fill(act, false);
        curSlot = 0;
        downTime = 0;
        long start = base + lead * 1000000L;
        ArrayList<long[]> fr = new ArrayList<>();
        for (long[] e : ev) {
            if (stopFlag) break;
            fr.add(e);
            if (e[1] == 0 && e[2] == 0) {
                long target = start + e[0] * 1000L;
                waitUntil(target);
                if (stopFlag) break;
                injectFrame(fr);
                fr.clear();
                long late = (System.nanoTime() - target) / 1000L;
                if (late < 0) late = 0;
                nFr++;
                sumLateUs += late;
                if (!firstSet) { firstLateUs = late; firstSet = true; }
            }
        }
        liftAll();
    }

    // ---------- REFAZER ----------
    // Prepara tudo JA no começo da contagem (ler arquivo, shell, InputManager) e espera beginPlay().
    static void armPlay(final int slot) {
        if (state != 0) return;
        state = 2;
        stopFlag = false;
        playGo = false;
        new Thread(() -> {
            prio();
            try {
                ArrayList<long[]> ev = new ArrayList<>();
                long lead = 0;
                String d = null;
                BufferedReader r = new BufferedReader(new FileReader(file(slot)));
                String line;
                while ((line = r.readLine()) != null) {
                    String[] s = line.split(" ");
                    if (s[0].equals("lead")) lead = Long.parseLong(s[1]);
                    else if (s[0].equals("dev")) d = s[1];
                    else if (s.length == 4) ev.add(new long[]{Long.parseLong(s[0]), Long.parseLong(s[1]), Long.parseLong(s[2]), Long.parseLong(s[3])});
                }
                r.close();
                if (d == null) throw new Exception("gravação sem dispositivo");
                loadMax(d);
                initInject();

                while (!playGo && !stopFlag) Thread.sleep(2);
                if (stopFlag) { say("Parado."); return; }
                say("Refazendo a fase " + slot + "... não toque na tela. ■ para parar.");

                nFr = 0; sumLateUs = 0; firstLateUs = 0; firstSet = false;
                long base = playT0;
                int round = 0;
                while (true) {
                    round++;
                    if (loop && round > 1) say("Rodada " + round + "... ■ para parar.");
                    playOnce(ev, lead, base);
                    if (stopFlag || !loop) break;
                    say("Repetindo em 2 s... ■ para parar.");
                    for (int i = 0; i < 20 && !stopFlag; i++) Thread.sleep(100);
                    if (stopFlag) break;
                    base = System.nanoTime();
                }
                String m = nFr > 0
                    ? " Atraso: médio " + ms(sumLateUs / nFr) + " ms, 1º toque +" + ms(firstLateUs) + " ms (" + nFr + " quadros)."
                    : "";
                say((stopFlag ? "Parado." : "Fim da gravação. Aperte ▶ para refazer.") + m);
            } catch (Throwable t) {
                try { liftAll(); } catch (Throwable ignored) {}
                imgr = null;
                inj = null;
                say("Erro: " + msgOf(t));
            } finally {
                state = 0;
            }
        }).start();
    }

    // a contagem acabou: o tempo do refazer comeca a contar agora
    static void beginPlay() {
        playT0 = System.nanoTime();
        playGo = true;
    }
}
