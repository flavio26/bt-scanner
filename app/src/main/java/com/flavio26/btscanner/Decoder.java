package com.flavio26.btscanner;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Lee códigos de barras de un fotograma de cámara (plano Y de NV21) con ZXing.
 * Recorta la zona central y prueba girada 90° (código horizontal en pantalla vertical) y sin girar.
 * Sin dependencias de Android.
 */
final class Decoder {
    static final class Hit {
        final String text, format;
        Hit(String text, String format) { this.text = text; this.format = format; }
    }

    private final MultiFormatReader fast = new MultiFormatReader(), hard = new MultiFormatReader();
    private int frame;

    Decoder() {
        fast.setHints(hints(false));
        hard.setHints(hints(true));
    }

    private static Map<DecodeHintType, Object> hints(boolean tryHarder) {
        Map<DecodeHintType, Object> hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        List<BarcodeFormat> f = new ArrayList<BarcodeFormat>();
        f.add(BarcodeFormat.CODE_128); f.add(BarcodeFormat.CODE_39); f.add(BarcodeFormat.CODE_93);
        f.add(BarcodeFormat.EAN_13); f.add(BarcodeFormat.EAN_8); f.add(BarcodeFormat.UPC_A); f.add(BarcodeFormat.UPC_E);
        f.add(BarcodeFormat.ITF); f.add(BarcodeFormat.QR_CODE); f.add(BarcodeFormat.DATA_MATRIX); f.add(BarcodeFormat.PDF_417);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, f);
        if (tryHarder) hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        return hints;
    }

    /**
     * @param y   fotograma (al menos w*h bytes de luminancia)
     * @param cw  ancho del recorte central (en coordenadas del fotograma)
     * @param ch  alto del recorte central
     */
    Hit decode(byte[] y, int w, int h, int cw, int ch) {
        cw = Math.max(16, Math.min(w, cw)); ch = Math.max(16, Math.min(h, ch));
        int x0 = (w - cw) / 2, y0 = (h - ch) / 2;
        byte[] crop = new byte[cw * ch];
        for (int r = 0; r < ch; r++) System.arraycopy(y, (y0 + r) * w + x0, crop, r * cw, cw);
        byte[] rot = rotate90(crop, cw, ch);
        // pasada rápida en cada fotograma; la pasada a fondo (TRY_HARDER) uno de cada tres
        Hit hit = tryDecode(fast, rot, ch, cw);
        if (hit == null) hit = tryDecode(fast, crop, cw, ch);
        if (hit == null && (frame++ % 3 == 0)) {
            hit = tryDecode(hard, rot, ch, cw);
            if (hit == null) hit = tryDecode(hard, crop, cw, ch);
            // otro umbralizado: ayuda a DataMatrix/QR con ruido o brillo irregular
            if (hit == null) hit = tryDecode(hard, crop, cw, ch, true);
        }
        return hit;
    }

    /** Pasada a fondo en las dos orientaciones (para pruebas y lecturas difíciles). */
    Hit decodeHard(byte[] y, int w, int h, int cw, int ch) {
        frame = 0;
        return decode(y, w, h, cw, ch);
    }

    private static Hit tryDecode(MultiFormatReader reader, byte[] lum, int w, int h) {
        return tryDecode(reader, lum, w, h, false);
    }

    private static Hit tryDecode(MultiFormatReader reader, byte[] lum, int w, int h, boolean global) {
        try {
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(lum, w, h, 0, 0, w, h, false);
            Result r = reader.decodeWithState(new BinaryBitmap(global ? new GlobalHistogramBinarizer(src) : new HybridBinarizer(src)));
            String text = Protocol.clean(r.getText());
            return text.length() == 0 ? null : new Hit(text, r.getBarcodeFormat().name());
        } catch (ReaderException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    /** Gira 90° en sentido horario una imagen de w x h (el resultado es h x w). */
    static byte[] rotate90(byte[] src, int w, int h) {
        byte[] dst = new byte[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) dst[x * h + (h - 1 - y)] = src[row + x];
        }
        return dst;
    }
}
