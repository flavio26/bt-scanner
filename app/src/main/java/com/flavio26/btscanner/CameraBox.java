package com.flavio26.btscanner;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/** Coloca la vista de cámara (primer hijo) a pantalla completa recortando, sin deformar la imagen. */
final class CameraBox extends FrameLayout {
    private float aspect = 16f / 9f; // alto / ancho de la vista de cámara en vertical
    CameraBox(Context c) { super(c); setClipChildren(true); }
    void setPreviewAspect(int previewW, int previewH, boolean rotated) {
        aspect = rotated ? previewW / (float) previewH : previewH / (float) previewW;
        requestLayout();
    }
    /** Fracción visible del alto de la imagen (para recortar la zona de lectura). */
    float visibleHeightFraction() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return 1f;
        float ph = w * aspect, pw = w;
        if (ph < h) { pw = h / aspect; ph = h; }
        return Math.min(1f, h / ph);
    }
    float visibleWidthFraction() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return 1f;
        float ph = w * aspect, pw = w;
        if (ph < h) { pw = h / aspect; }
        return Math.min(1f, w / pw);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        float ph = w * aspect, pw = w;
        if (ph < h) { pw = h / aspect; ph = h; }
        int x = (int) ((w - pw) / 2), y = (int) ((h - ph) / 2);
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (i == 0) {
                v.measure(MeasureSpec.makeMeasureSpec((int) pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((int) ph, MeasureSpec.EXACTLY));
                v.layout(x, y, x + (int) pw, y + (int) ph);
            } else {
                v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                v.layout(0, 0, w, h);
            }
        }
    }
}
