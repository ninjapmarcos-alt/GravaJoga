package com.exemplo.gravajoga;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import rikka.shizuku.Shizuku;

// Grava e refaz eventos brutos da tela de toque (/dev/input/eventN) usando o Shizuku.
public class Recorder {
    static boolean is64 = android.os.Process.is64Bit();
    static volatile int state = 0;           // 0 parado, 1 gravando, 2 refazendo
    static volatile boolean stopFlag = false;
    static Process proc;
    static File dir;
    static Listener listener;

    interface Listener { void msg(String s); }

    static void say(String s) {
        Listener l = listener;
        if (l != null) l.msg(s);
    }

    static File file(int slot) { return new File(dir, "rec_" + slot + ".txt"); }

    // tamanho de um input_event (depende se o shell do sistema e 32 ou 64 bits)
    static int rec() { return is64 ? 24 : 16; }

    // roda um comando no shell com permissao do Shizuku
    static Process sh(String cmd) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", cmd}, null, null});
    }

    // pergunta ao proprio shell se ele e 32 ou 64 bits
    static void detectBits() {
        try {
            Process p = sh("getconf LONG_BIT");
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String l = r.readLine();
            if (l != null) {
                l = l.trim();
                if (l.equals("64")) is64 = true;
                else if (l.equals("32")) is64 = false;
            }
            p.destroy();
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

    // le o que o comando escreve no erro, em segundo plano
    static StringBuffer drain(final Process p) {
        final StringBuffer sb = new StringBuffer();
        Thread t = new Thread(() -> {
            try {
                InputStream e = p.getErrorStream();
                byte[] x = new byte[256];
                int n;
                while ((n = e.read(x)) > 0) sb.append(new String(x, 0, n));
            } catch (Exception ignored) {}
        });
        t.setDaemon(true);
        t.start();
        return sb;
    }

    // ---------- GRAVAR ----------
    static void startRec(final int slot, final String dev) {
        if (state != 0) return;
        state = 1;
        stopFlag = false;
        say("Gravando a fase " + slot + "... jogue! Aperte ■ para parar.");
        new Thread(() -> {
            long t0 = System.nanoTime();
            ArrayList<long[]> ev = new ArrayList<>();
            long leadMs = 0;
            String err = "";
            try {
                detectBits();
                proc = sh("cat " + dev);
                InputStream in = proc.getInputStream();
                byte[] b = new byte[rec()];
                long first = -1;
                while (readFully(in, b)) {
                    ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                    long sec = is64 ? bb.getLong() : bb.getInt();
                    long usec = is64 ? bb.getLong() : bb.getInt();
                    int type = bb.getShort() & 0xffff;
                    int code = bb.getShort() & 0xffff;
                    int val = bb.getInt();
                    long ts = sec * 1000000L + usec;
                    if (first < 0) {
                        first = ts;
                        leadMs = (System.nanoTime() - t0) / 1000000L;
                    }
                    ev.add(new long[]{ts - first, type, code, val});
                }
                if (ev.isEmpty() && !stopFlag) err = errText(proc);
            } catch (Exception e) {
                if (!stopFlag) err = String.valueOf(e.getMessage());
            }
            state = 0;
            if (!err.isEmpty()) { say("Erro: " + err); return; }
            trim(ev);
            if (ev.isEmpty()) { say("Nada foi gravado. Toque na tela do jogo durante a gravação."); return; }
            try {
                save(slot, dev, leadMs, ev);
                say("Fase " + slot + " salva (" + ev.size() + " eventos, " + (is64 ? "64" : "32") + " bits). Aperte ▶ no início da fase.");
            } catch (Exception e) {
                say("Erro ao salvar: " + e.getMessage());
            }
        }).start();
    }

    static void stopRec() {
        stopFlag = true;
        try { if (proc != null) proc.destroy(); } catch (Exception ignored) {}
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

    // ---------- REFAZER ----------
    static void put(ByteArrayOutputStream o, int type, int code, int value) {
        int r = rec();
        ByteBuffer bb = ByteBuffer.allocate(r).order(ByteOrder.LITTLE_ENDIAN);
        if (is64) { bb.putLong(0); bb.putLong(0); } else { bb.putInt(0); bb.putInt(0); }
        bb.putShort((short) type);
        bb.putShort((short) code);
        bb.putInt(value);
        o.write(bb.array(), 0, r);
    }

    static void waitUntil(long t) {
        long d;
        while ((d = t - System.nanoTime()) > 0) {
            if (stopFlag) return;
            if (d > 2000000L) LockSupport.parkNanos(d - 1000000L);
            else Thread.yield();
        }
    }

    static void play(final int slot) {
        if (state != 0) return;
        state = 2;
        stopFlag = false;
        say("Refazendo a fase " + slot + "... não toque na tela. ■ para parar.");
        new Thread(() -> {
            Process p = null;
            OutputStream os = null;
            StringBuffer eb = null;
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
                detectBits();
                p = sh("cat > " + d);
                eb = drain(p);
                os = new BufferedOutputStream(p.getOutputStream(), 8192);
                long start = System.nanoTime() + lead * 1000000L;
                Set<Integer> active = new HashSet<>();
                int cur = 0;
                ByteArrayOutputStream fb = new ByteArrayOutputStream();
                for (long[] e : ev) {
                    if (stopFlag) break;
                    int type = (int) e[1], code = (int) e[2], val = (int) e[3];
                    put(fb, type, code, val);
                    if (type == 3 && code == 0x2f) cur = val;
                    if (type == 3 && code == 0x39) {
                        if (val != -1) active.add(cur); else active.remove(cur);
                    }
                    if (type == 0 && code == 0) {
                        waitUntil(start + e[0] * 1000L);
                        if (stopFlag) break;
                        os.write(fb.toByteArray());
                        os.flush();
                        fb.reset();
                    }
                }
                // levanta qualquer dedo que ficou apertado
                fb.reset();
                for (int sl : active) {
                    put(fb, 3, 0x2f, sl);
                    put(fb, 3, 0x39, -1);
                }
                if (!active.isEmpty()) {
                    put(fb, 1, 0x14a, 0);
                    put(fb, 0, 0, 0);
                    os.write(fb.toByteArray());
                    os.flush();
                }
                say(stopFlag ? "Parado." : "Fim da gravação.");
            } catch (Exception e) {
                try { Thread.sleep(300); } catch (Exception ignored) {}
                say("Erro: " + e.getMessage() + (eb != null && eb.length() > 0 ? " | " + eb : "") + " [" + (is64 ? "64" : "32") + " bits]");
            } finally {
                try { if (os != null) os.close(); } catch (Exception ignored) {}
                try { if (p != null) p.destroy(); } catch (Exception ignored) {}
                state = 0;
            }
        }).start();
    }
}
