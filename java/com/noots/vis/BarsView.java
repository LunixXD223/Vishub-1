package com.noots.vis;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;

import com.airbnb.lottie.LottieAnimationView;

/**
 * Pengganti LottieAnimationView untuk gelombang (voiceprint).
 * Turunan LottieAnimationView supaya check-cast di kode vendor tetap lolos,
 * tapi onDraw menggambar 6 batang dari data FFT (VisHub) dan tidak memanggil super.
 * Kalau Visualizer tidak aktif, batang bergerak sendiri (fallback, mirip animasi lama).
 */
public class BarsView extends LottieAnimationView {
    private static final int BARS = 6;
    // Perkiraan dari screenshot (bukan angka dari voiceprintDark.json). Ubah di sini kalau perlu.
    private static final float BAR_W_DP = 1.6f;   // lebar batang
    private static final float GAP_DP = 1.5f;     // jarak antar batang
    private static final float MAX_H_DP = 8.5f;   // tinggi maksimum batang
    private static final int COLOR = 0xE6FFFFFF;  // putih ~90%
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private volatile byte[] data;

    // Sama persis dengan konstruktor LottieAnimationView di plugin ini: (Context), (Context,int), (Context,AttributeSet)
    public BarsView(Context c) { super(c); init(); }
    public BarsView(Context c, int i) { super(c, i); init(); }
    public BarsView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        paint.setColor(COLOR);
        paint.setStyle(Paint.Style.FILL);
        VisHub.register(this);
    }

    /** Dipanggil VisHub lewat refleksi: 6 byte, 0..127. */
    public void x(byte[] d) {
        data = d;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        float barW = BAR_W_DP * d;
        float gap = GAP_DP * d;
        float total = BARS * barW + (BARS - 1) * gap;
        float maxH = Math.min(MAX_H_DP * d, h);
        float minH = barW; // titik bulat kalau hening
        float x0 = (w - total) / 2f;
        float cy = h / 2f;
        boolean live = VisHub.isActive();
        byte[] dt = data;
        double t = SystemClock.uptimeMillis();
        for (int i = 0; i < BARS; i++) {
            float frac;
            if (live && dt != null && i < dt.length) {
                int v = dt[i];
                if (v < 0) v = 127;
                frac = v / 127f;
            } else {
                frac = (float) (0.55 + 0.4 * Math.sin(t / 220.0 + i * 1.1));
            }
            float bh = Math.max(minH, frac * maxH);
            float left = x0 + i * (barW + gap);
            rect.set(left, cy - bh / 2f, left + barW, cy + bh / 2f);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
        }
        if (!live) postInvalidateOnAnimation();
    }

    /** Dipanggil dari smali (k6/j): BarsView hanya untuk Lottie voiceprint, selain itu Lottie biasa. */
    public static LottieAnimationView create(Context c, Object data) {
        try {
            if (data != null && String.valueOf(data).toLowerCase().contains("voiceprint")) {
                return new BarsView(c);
            }
        } catch (Throwable ignored) {
        }
        return new LottieAnimationView(c);
    }
}
