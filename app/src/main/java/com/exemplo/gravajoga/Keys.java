package com.exemplo.gravajoga;

import java.io.BufferedReader;
import java.io.InputStreamReader;

// Escuta teclas de QUALQUER dispositivo de entrada (teclado de PC, volume, botoes de controle)
// lendo o getevent pelo Shizuku. Cada tecla pode ser ligada a uma acao do painel.
public class Keys {
    interface Cb { void key(int code); }

    static final String[] ACTIONS = {"rec", "stop", "play", "loop", "slot", "home", "back", "recents", "notif"};
    static final String[] LABELS = {"Gravar ●", "Parar ■", "Refazer ▶", "Repetir ↻", "Trocar fase F", "Início ⌂", "Voltar ◁", "Recentes ▢", "Notificações ⌄"};

    static Process p;
    static volatile boolean run = false;

    // codigos 1..83 do Linux (teclado padrao)
    static final String NAMES = "ESC#1#2#3#4#5#6#7#8#9#0#MENOS#IGUAL#BACKSPACE#TAB#Q#W#E#R#T#Y#U#I#O#P#ABRECOLCH#FECHACOLCH#ENTER#CTRL#A#S#D#F#G#H#J#K#L#PONTOVIRG#APOSTROFO#CRASE#SHIFT#BARRAINV#Z#X#C#V#B#N#M#VIRGULA#PONTO#BARRA#SHIFTD#ASTERISCO#ALT#ESPACO#CAPS#F1#F2#F3#F4#F5#F6#F7#F8#F9#F10#NUMLOCK#SCROLL#KP7#KP8#KP9#KPMENOS#KP4#KP5#KP6#KPMAIS#KP1#KP2#KP3#KP0#KPPONTO";

    static String keyName(int c) {
        if (c <= 0) return "nenhuma";
        String[] n = NAMES.split("#");
        if (c <= n.length) return n[c - 1];
        switch (c) {
            case 87: return "F11";
            case 88: return "F12";
            case 96: return "KPENTER";
            case 97: return "CTRLD";
            case 98: return "KPBARRA";
            case 100: return "ALTGR";
            case 102: return "HOME";
            case 103: return "CIMA";
            case 104: return "PAGEUP";
            case 105: return "ESQUERDA";
            case 106: return "DIREITA";
            case 107: return "END";
            case 108: return "BAIXO";
            case 109: return "PAGEDOWN";
            case 110: return "INSERT";
            case 111: return "DELETE";
            case 113: return "MUTE";
            case 114: return "VOLUME-";
            case 115: return "VOLUME+";
            case 116: return "POWER";
            case 304: return "BOTAO A";
            case 305: return "BOTAO B";
            case 307: return "BOTAO X";
            case 308: return "BOTAO Y";
            case 310: return "L1";
            case 311: return "R1";
            case 312: return "L2";
            case 313: return "R2";
            case 314: return "SELECT";
            case 315: return "START";
            default: return "tecla " + c;
        }
    }

    static void start(final String touchDev, final Cb cb) {
        stop();
        run = true;
        new Thread(() -> {
            try {
                Process q = Recorder.sh("getevent");
                p = q;
                BufferedReader r = new BufferedReader(new InputStreamReader(q.getInputStream()));
                String line;
                while (run && (line = r.readLine()) != null) {
                    String[] t = line.trim().split(" +");
                    if (t.length < 4 || !t[0].startsWith("/dev/input/") || !t[0].endsWith(":")) continue;
                    if (!t[1].equals("0001")) continue;
                    int code = Integer.parseInt(t[2], 16);
                    long val = Long.parseLong(t[3], 16);
                    if (val != 1) continue;                        // so quando aperta (nao quando solta)
                    if (code >= 0x140 && code <= 0x14f) continue;  // toque / caneta
                    String dev = t[0].substring(0, t[0].length() - 1);
                    if (touchDev != null && dev.equals(touchDev)) continue;
                    cb.key(code);
                }
            } catch (Throwable t) {
                if (run) Recorder.say("Teclas: erro " + Recorder.msgOf(t));
            }
        }).start();
    }

    static void stop() {
        run = false;
        final Process q = p;
        p = null;
        if (q != null) new Thread(() -> { try { q.destroy(); } catch (Throwable ignored) {} }).start();
    }
}
