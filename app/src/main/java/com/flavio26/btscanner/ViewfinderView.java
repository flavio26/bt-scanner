package com.flavio26.btscanner;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/** Capa sobre la cámara: oscurece fuera del marco, esquinas naranjas y láser rojo mientras escanea. */
final class ViewfinderView extends View {
    static final float BOX_W = 0.86f, BOX_H = 0.56f;
    private final Paint mask = new Paint(), corner = new Paint(Paint.ANTI_ALIAS_FLAG), laser = new Paint(Paint.ANTI_ALIAS_FLAG),
        glow = new Paint(Paint.ANTI_ALIAS_FLAG), flash = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private boolean scanning;
    private long flashUntil;
    private int flashColor = 0xFF2ECC71;
    private String hint = "";
    private final float dp;

    ViewfinderView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        mask.setColor(0x99000000);
        corner.setColor(0xFFFF9900); corner.setStyle(Paint.Style.STROKE); corner.setStrokeWidth(4 * dp); corner.setStrokeCap(Paint.Cap.ROUND);
        laser.setColor(0xFFFF2020); laser.setStrokeWidth(2.5f * dp);
        glow.setColor(0x55FF2020); glow.setStrokeWidth(10 * dp);
        text.setColor(0xCCFFFFFF); text.setTextSize(13 * dp); text.setTextAlign(Paint.Align.CENTER);
    }

    void setScanning(boolean s) { scanning = s; invalidate(); }
    void setHint(String h) { hint = h == null ? "" : h; invalidate(); }
    void flash(boolean ok) { flashColor = ok ? 0xFF2ECC71 : 0xFFE74C3C; flashUntil = SystemClock.uptimeMillis() + 260; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float bw = w * BOX_W, bh = h * BOX_H;
        box.set((w - bw) / 2f, (h - bh) / 2f, (w + bw) / 2f, (h + bh) / 2f);
        c.drawRect(0, 0, w, box.top, mask);
        c.drawRect(0, box.bottom, w, h, mask);
        c.drawRect(0, box.top, box.left, box.bottom, mask);
        c.drawRect(box.right, box.top, w, box.bottom, mask);
        float L = 26 * dp;
        c.drawLine(box.left, box.top, box.left + L, box.top, corner); c.drawLine(box.left, box.top, box.left, box.top + L, corner);
        c.drawLine(box.right, box.top, box.right - L, box.top, corner); c.drawLine(box.right, box.top, box.right, box.top + L, corner);
        c.drawLine(box.left, box.bottom, box.left + L, box.bottom, corner); c.drawLine(box.left, box.bottom, box.left, box.bottom - L, corner);
        c.drawLine(box.right, box.bottom, box.right - L, box.bottom, corner); c.drawLine(box.right, box.bottom, box.right, box.bottom - L, corner);
        long now = SystemClock.uptimeMillis();
        if (scanning) {
            float cy = box.centerY();
            float wob = (float) Math.sin(now / 90.0) * 1.5f * dp;
            laser.setShader(new LinearGradient(box.left, 0, box.right, 0, new int[] {0x00FF2020, 0xFFFF2020, 0xFFFF6060, 0xFFFF2020, 0x00FF2020},
                null, Shader.TileMode.CLAMP));
            c.drawLine(box.left + 6 * dp, cy + wob, box.right - 6 * dp, cy + wob, glow);
            c.drawLine(box.left + 6 * dp, cy + wob, box.right - 6 * dp, cy + wob, laser);
        } else if (hint.length() > 0) {
            c.drawText(hint, w / 2f, box.centerY() + 5 * dp, text);
        }
        if (now < flashUntil) {
            flash.setColor((flashColor & 0x00FFFFFF) | (int) (0x70 * (flashUntil - now) / 260f) << 24);
            c.drawRect(box, flash);
        }
        if (scanning || now < flashUntil) postInvalidateOnAnimation();
    }
}
