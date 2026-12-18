package com.flavio26.btscanner;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Pruebas en PC de la lógica sin Android: protocolo, decodificador y actualizador. */
public final class LogicTest {
    static int pass, fail;
    static void check(boolean ok, String name) { if (ok) pass++; else { fail++; System.out.println("FAIL " + name); } }

    public static void main(String[] a) throws Exception {
        // --- protocolo
        check(Protocol.enc("LPN AB/1+ñ").equals("LPN%20AB%2F1%2B%C3%B1"), "enc como encodeURIComponent");
        check(Protocol.dec(Protocol.enc("X00ABC\u001D10LOT 5 ñ€😀")).equals("X00ABC\u001D10LOT 5 ñ€😀"), "enc/dec ida y vuelta");
        check(Protocol.dec("100%").equals("100%"), "dec tolera % suelto");
        check(Protocol.dec("%zz%4").equals("%zz%4"), "dec tolera % mal formado");
        String msg = Protocol.scanMsg(123, "CODE_128", "tsX0a1b2c3d4e5f6g7h8i9j0k1l2m3");
        check(msg.equals("S\t123\tCODE_128\ttsX0a1b2c3d4e5f6g7h8i9j0k1l2m3\n"), "scanMsg formato");
        List<byte[]> ch = Protocol.chunk(msg, 23);
        boolean sizes = true; for (byte[] c : ch) sizes &= c.length <= 20;
        check(sizes && ch.size() == (msg.length() + 19) / 20, "chunk a 20 bytes con MTU 23");
        check(Protocol.chunk(msg, 517).size() == 1, "chunk con MTU grande = 1 trozo (tope 180)");
        check(Protocol.chunk(msg, 10).get(0).length == 20, "MTU absurdo -> mínimo 20");
        Protocol.Assembler as = new Protocol.Assembler();
        int lines = 0; String got = null;
        for (byte[] c : ch) { List<String> l = as.feed(c); lines += l.size(); if (!l.isEmpty()) got = l.get(0); }
        check(lines == 1 && got.equals(msg.trim()) && as.pending() == 0, "assembler recompone");
        List<String> two = as.feed("A\t1\tok\tBuscado\nP\tMi%20web%20AB12\n".getBytes("UTF-8"));
        check(two.size() == 2, "assembler 2 líneas en un trozo");
        String[] f = Protocol.parse(two.get(1));
        check(f[0].equals("P") && f[1].equals("Mi web AB12"), "parse decodifica campos");
        check(Protocol.parse("A\t5\terr\tNo%20encontrado")[3].equals("No encontrado"), "parse ack err");
        as.feed(new byte[5000]);
        check(as.pending() == 0, "assembler descarta basura sin fin de línea");
        check(Protocol.clean(" \u001D0012345\r\n").equals("\u001D0012345") || Protocol.clean(" \u001D0012345\r\n").equals("0012345"), "clean quita control");
        check(Protocol.clean("AB\u0000C").equals("ABC"), "clean quita NUL");
        check(Protocol.isRepeat("X", 1000, "X", 0, 2500) && !Protocol.isRepeat("X", 3000, "X", 0, 2500) && !Protocol.isRepeat("Y", 10, "X", 0, 2500), "dedupe continuo");
        check(Protocol.needsConfirm("ITF") && !Protocol.needsConfirm("CODE_128") && !Protocol.needsConfirm("QR_CODE"), "confirmación por formato");

        // --- decodificador con fotogramas sintéticos (1280x720, cámara girada 90º como en un móvil en vertical)
        Decoder d = new Decoder();
        Object[][] cases = {
            {BarcodeFormat.CODE_128, "LPNRR123456789"}, {BarcodeFormat.CODE_128, "X001ABCDEF"}, {BarcodeFormat.CODE_128, "P-1-A123B456"},
            {BarcodeFormat.CODE_128, "tsX0123abcd"}, {BarcodeFormat.CODE_128, "B07XJ8C8F5"}, {BarcodeFormat.EAN_13, "8410076472007"},
            {BarcodeFormat.UPC_A, "036000291452"}, {BarcodeFormat.CODE_39, "ABC-1234"}, {BarcodeFormat.ITF, "15400141288763"},
            {BarcodeFormat.QR_CODE, "https://example.com/item?id=42"}, {BarcodeFormat.DATA_MATRIX, "010841007647200721ABC123"},
        };
        Random rnd = new Random(7);
        for (Object[] c : cases) {
            BarcodeFormat fmt = (BarcodeFormat) c[0]; String text = (String) c[1];
            for (int rot = 0; rot < 2; rot++) {
                byte[] frame = frame(fmt, text, rot == 1, rnd);
                Decoder.Hit h = d.decode(frame, 1280, 720, 760, 640);
                if (h == null) h = d.decodeHard(frame, 1280, 720, 760, 640);
                check(h != null && h.text.equals(text) && h.format.equals(fmt.name()), "decode " + fmt + " " + text + (rot == 1 ? " (horizontal en pantalla)" : " (vertical)") + " -> " + (h == null ? "null" : h.format + ":" + h.text));
            }
        }
        // GS1-128 (SSCC): FNC1 inicial
        Map<EncodeHintType, Object> gs1 = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
        gs1.put(EncodeHintType.GS1_FORMAT, Boolean.TRUE);
        byte[] sscc = render(new MultiFormatWriter().encode("00384100764720000017", BarcodeFormat.CODE_128, 0, 0, gs1), true, rnd);
        Decoder.Hit hs = d.decode(sscc, 1280, 720, 760, 640);
        check(hs != null && hs.text.endsWith("00384100764720000017"), "decode SSCC GS1-128 -> " + (hs == null ? "null" : hs.text));
        // fotograma vacío con ruido: nada
        byte[] noise = new byte[1280 * 720 * 3 / 2]; rnd.nextBytes(noise);
        check(d.decode(noise, 1280, 720, 760, 640) == null, "ruido no da falsos positivos");
        long t0 = System.nanoTime(); int n = 20;
        byte[] f128 = frame(BarcodeFormat.CODE_128, "LPNRR123456789", true, rnd);
        for (int i = 0; i < n; i++) d.decode(f128, 1280, 720, 760, 640);
        System.out.println("decode medio en PC: " + (System.nanoTime() - t0) / n / 1000000 + " ms");
        long t1 = System.nanoTime();
        for (int i = 0; i < 30; i++) d.decode(noise, 1280, 720, 760, 640);
        System.out.println("fotograma sin codigo en PC (media con 1 de cada 3 a fondo): " + (System.nanoTime() - t1) / 30 / 1000000 + " ms");
        byte[] paper = new byte[1280 * 720 * 3 / 2];
        for (int i = 0; i < 1280 * 720; i++) paper[i] = (byte) (185 + (i % 1280) / 64 + rnd.nextInt(12)); // papel con degradado
        for (int y = 200; y < 520; y += 40) for (int x = 300; x < 980; x++) paper[y * 1280 + x] = 60; // líneas de texto
        long t2 = System.nanoTime();
        for (int i = 0; i < 30; i++) d.decode(paper, 1280, 720, 760, 640);
        System.out.println("fotograma realista sin codigo: " + (System.nanoTime() - t2) / 30 / 1000000 + " ms");
        int fastHits = 0;
        for (Object[] c : cases) { Decoder fd = new Decoder(); fd.decode(new byte[1280*720*3/2], 1280, 720, 760, 640); // consume el turno "a fondo"
            byte[] fr = frame((BarcodeFormat) c[0], (String) c[1], true, rnd); Decoder.Hit h = fd.decode(fr, 1280, 720, 760, 640); if (h != null) fastHits++; }
        System.out.println("leidos solo con la pasada rapida: " + fastHits + "/" + cases.length);
        check(fastHits >= cases.length - 2, "la pasada rapida lee casi todo");

        // --- actualizador
        check(UpdateLogic.isNewer("v1.0.1", "1.0.0") && !UpdateLogic.isNewer("v1.0.0", "1.0.0"), "isNewer");
        check(UpdateLogic.trustedUrl("https://github.com/flavio26/bt-scanner/releases/download/v1.0.1/BTScanner-1.0.1.apk")
            && !UpdateLogic.trustedUrl("https://github.com/flavio26/gatris/releases/download/v1/x.apk"), "trustedUrl apunta a bt-scanner");

        // vectores para la prueba del userscript (mismo protocolo en JS)
        Writer w = new OutputStreamWriter(new FileOutputStream(a.length > 0 ? a[0] : "vectors.json"), "UTF-8");
        String[] codes = {"LPNRR123456789", "X001ABCDEF", "00384100764720000017", "AB12 ñ/+%", "P-1-A123B456"};
        w.write("[");
        for (int i = 0; i < codes.length; i++) {
            String m = Protocol.scanMsg(1000 + i, "CODE_128", codes[i]);
            w.write((i > 0 ? "," : "") + "{\"code\":\"" + codes[i].replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"id\":" + (1000 + i) + ",\"chunks\":[");
            List<byte[]> cc = Protocol.chunk(m, 23);
            for (int j = 0; j < cc.size(); j++) {
                w.write(j > 0 ? "," : ""); w.write("[");
                for (int k = 0; k < cc.get(j).length; k++) w.write((k > 0 ? "," : "") + (cc.get(j)[k] & 0xff));
                w.write("]");
            }
            w.write("]}");
        }
        w.write("]");
        w.close();

        System.out.println("PASS " + pass + "  FAIL " + fail);
        if (fail > 0) System.exit(1);
    }

    static byte[] frame(BarcodeFormat fmt, String text, boolean horizontalOnScreen, Random rnd) throws Exception {
        boolean twoD = fmt == BarcodeFormat.QR_CODE || fmt == BarcodeFormat.DATA_MATRIX;
        Map<EncodeHintType, Object> hh = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
        if (fmt == BarcodeFormat.DATA_MATRIX) hh.put(EncodeHintType.DATA_MATRIX_SHAPE, com.google.zxing.datamatrix.encoder.SymbolShapeHint.FORCE_SQUARE);
        BitMatrix m = new MultiFormatWriter().encode(text, fmt, 0, 0, hh);
        // 2D no depende de la orientación (lo comprueba ZXing); girarlo aquí solo mete artefactos del pintado
        return render(m, horizontalOnScreen && !twoD, rnd);
    }

    /** Pinta el código en un fotograma NV21 1280x720 con ruido. horizontalOnScreen: barras verticales en el fotograma. */
    static byte[] render(BitMatrix m, boolean horizontalOnScreen, Random rnd) {
        int W = 1280, H = 720;
        byte[] f = new byte[W * H * 3 / 2];
        for (int i = 0; i < W * H; i++) f[i] = (byte) (195 + rnd.nextInt(35)); // papel blanco
        int mw = m.getWidth(), mh = Math.max(m.getHeight(), 1);
        boolean oneD = m.getHeight() <= 1 || m.getHeight() < mw / 8;
        // tamaño objetivo: 1D ocupa ~420 px de largo, 2D ~ 260 px
        int len = oneD ? 420 : 260;
        float scale = oneD ? len / (float) mw : Math.max(1, len / mw); // 2D: módulos de tamaño entero
        if (!oneD) len = (int) (mw * scale);
        int bh = oneD ? 150 : (int) (mh * scale);
        for (int y = 0; y < bh; y++) for (int x = 0; x < len; x++) {
            int mx = (int) (x / scale), my = oneD ? 0 : (int) (y / scale);
            if (mx >= mw || my >= m.getHeight()) continue;
            boolean black = m.get(mx, oneD ? 0 : my);
            int px, py;
            if (horizontalOnScreen) { px = W / 2 - bh / 2 + (bh - 1 - y); py = H / 2 - len / 2 + x; } // girado 90º en el fotograma
            else { px = W / 2 - len / 2 + x; py = H / 2 - bh / 2 + y; }
            if (px >= 0 && px < W && py >= 0 && py < H) f[py * W + px] = (byte) (black ? 30 + rnd.nextInt(25) : 200 + rnd.nextInt(30));
        }
        return f;
    }
}
