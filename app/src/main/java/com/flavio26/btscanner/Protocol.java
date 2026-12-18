package com.flavio26.btscanner;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Protocolo BLE entre el móvil (servidor GATT) y el userscript del PC (Web Bluetooth).
 * Mensajes de texto ASCII terminados en '\n', campos separados por TAB y codificados como
 * encodeURIComponent de JavaScript. Se trocean al tamaño del MTU (mínimo 20 bytes).
 *   Móvil -> PC (notify en SCAN): "S\tid\tformato\tcódigo"  |  "H\tversión\tnombre"
 *   PC -> Móvil (write en CMD):   "A\tid\tok|err\ttexto"     |  "P\tpágina"  |  "M\ttexto"
 * Sin dependencias de Android para poder probarlo en el PC.
 */
final class Protocol {
    static final UUID SERVICE = UUID.fromString("6e5a0001-5c1d-4b6f-9a2e-a7b3c0de2026");
    static final UUID SCAN_CHAR = UUID.fromString("6e5a0002-5c1d-4b6f-9a2e-a7b3c0de2026");
    static final UUID CMD_CHAR = UUID.fromString("6e5a0003-5c1d-4b6f-9a2e-a7b3c0de2026");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    static final int MIN_CHUNK = 20, MAX_CHUNK = 180, MAX_LINE = 4096;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String UNRESERVED = "-_.!~*'()";
    private Protocol() {}

    /** Igual que encodeURIComponent de JavaScript. */
    static String enc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(UTF8)) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || UNRESERVED.indexOf(c) >= 0) sb.append((char) c);
            else sb.append('%').append(String.format(Locale.ROOT, "%02X", c));
        }
        return sb.toString();
    }

    /** Inverso de enc (decodeURIComponent tolerante: un '%' mal formado se deja tal cual). */
    static String dec(String s) {
        if (s == null) return "";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '%' && hexOk(s, i + 1)) {
                o.write(Integer.parseInt(s.substring(i + 1, i + 3), 16)); i += 2;
            } else {
                int cp = s.codePointAt(i);
                byte[] b = new String(Character.toChars(cp)).getBytes(UTF8); o.write(b, 0, b.length);
                i += Character.charCount(cp) - 1;
            }
        }
        return new String(o.toByteArray(), UTF8);
    }
    private static boolean hexOk(String s, int i) {
        if (i + 2 > s.length()) return false;
        return Character.digit(s.charAt(i), 16) >= 0 && Character.digit(s.charAt(i + 1), 16) >= 0;
    }

    static String scanMsg(int id, String format, String code) { return "S\t" + id + "\t" + enc(format) + "\t" + enc(code) + "\n"; }
    static String helloMsg(String version, String name) { return "H\t" + enc(version) + "\t" + enc(name) + "\n"; }

    /** Divide un mensaje en trozos de como mucho (mtu - 3) bytes. */
    static List<byte[]> chunk(String msg, int mtu) {
        int size = Math.max(MIN_CHUNK, Math.min(MAX_CHUNK, mtu - 3));
        byte[] all = msg.getBytes(UTF8);
        List<byte[]> out = new ArrayList<byte[]>();
        for (int i = 0; i < all.length; i += size) {
            int n = Math.min(size, all.length - i);
            byte[] c = new byte[n];
            System.arraycopy(all, i, c, 0, n);
            out.add(c);
        }
        return out;
    }

    /** Separa los campos de una línea completa y los decodifica (el primero es el tipo). */
    static String[] parse(String line) {
        String[] f = line.split("\t", -1);
        for (int i = 1; i < f.length; i++) f[i] = dec(f[i]);
        return f;
    }

    /** Recompone líneas a partir de trozos que llegan por BLE. */
    static final class Assembler {
        private final StringBuilder buf = new StringBuilder();
        List<String> feed(byte[] data) {
            List<String> lines = new ArrayList<String>();
            if (data == null) return lines;
            buf.append(new String(data, UTF8));
            int nl;
            while ((nl = buf.indexOf("\n")) >= 0) {
                String line = buf.substring(0, nl).replace("\r", "");
                buf.delete(0, nl + 1);
                if (line.length() > 0) lines.add(line);
            }
            if (buf.length() > MAX_LINE) buf.setLength(0); // basura sin fin de línea: se descarta
            return lines;
        }
        int pending() { return buf.length(); }
    }

    /** Formatos con más riesgo de lecturas falsas: se exige leer el mismo código dos veces seguidas. */
    static boolean needsConfirm(String format) {
        return "ITF".equals(format) || "UPC_E".equals(format) || "EAN_8".equals(format) || "CODE_39".equals(format) || "CODE_93".equals(format);
    }

    /** En modo continuo, ignora el mismo código si se repite dentro de la ventana. */
    static boolean isRepeat(String code, long now, String lastCode, long lastTime, long windowMs) {
        return code != null && code.equals(lastCode) && now - lastTime < windowMs;
    }

    /** Limpia el texto leído: quita caracteres de control salvo GS (separador GS1), y espacios de los extremos. */
    static String clean(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == 29 || c >= 32) sb.append(c);
        }
        return sb.toString().trim();
    }
}
