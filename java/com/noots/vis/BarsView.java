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
    // Ukuran dihitung dari ukuran view (bukan dp tetap), jadi view yang lebih besar (kartu gede) otomatis ikut besar.
    // Perkiraan, bukan angka dari voiceprintDark.json. Ubah di sini kalau perlu.
    private static final float FILL_W = 0.96f;    // lebar seluruh batang / lebar view
    private static final float GAP_RATIO = 0.5f;  // jarak antar batang / lebar batang (kecil = batang lebih tebal)
    private static final float FILL_H = 0.56f;    // tinggi maksimum batang / tinggi view
    private static final int COLOR = 0xE6FFFFFF;  // putih ~90%
    // Pegas (bounce ala iPhone): tiap batang mengejar targetnya dengan sedikit overshoot.
    private static final float SPRING_K = 1000f;     // kekakuan: makin besar = makin cepat mengejar (terasa makin "ketat")
    private static final float DAMPING_RATIO = 0.7f; // 1.0 = tanpa bounce; 0.7 = bounce halus (~5%); 0.5 = bounce jelas (~16%)
    private static final float MAX_OVERSHOOT = 1.15f; // batas atas tinggi relatif (1.0 = tinggi nominal)
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private volatile byte[] data;
    private final float[] pos = new float[BARS]; // tinggi relatif tiap batang (0..~1.15)
    private final float[] vel = new float[BARS];
    private long lastNanos;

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
        float total = w * FILL_W;
        float barW = total / (BARS + (BARS - 1) * GAP_RATIO);
        float gap = barW * GAP_RATIO;
        float maxH = h * FILL_H;
        float minH = barW; // titik bulat kalau hening
        float x0 = (w - total) / 2f;
        float cy = h / 2f;
        boolean live = VisHub.isActive();
        byte[] dt = data;
        double t = SystemClock.uptimeMillis();

        long now = System.nanoTime();
        float step = lastNanos == 0 ? 0.016f : Math.min(0.05f, (now - lastNanos) / 1e9f);
        lastNanos = now;
        float damping = 2f * DAMPING_RATIO * (float) Math.sqrt(SPRING_K);
        boolean moving = false;

        for (int i = 0; i < BARS; i++) {
            float target;
            if (live) {
                // belum ada data = anggap hening (jangan animasi sendiri selama Visualizer aktif)
                int v = (dt != null && i < dt.length) ? dt[i] : 6;
                if (v < 0) v = 127;
                target = v / 127f;
            } else {
                target = (float) (0.55 + 0.4 * Math.sin(t / 220.0 + i * 1.1));
            }
            // integrasi pegas dalam langkah kecil supaya stabil
            float rem = step;
            while (rem > 0f) {
                float st = Math.min(rem, 0.004f);
                float acc = SPRING_K * (target - pos[i]) - damping * vel[i];
                vel[i] += acc * st;
                pos[i] += vel[i] * st;
                rem -= st;
            }
            if (pos[i] < 0f) { pos[i] = 0f; if (vel[i] < 0f) vel[i] = 0f; }
            if (pos[i] > MAX_OVERSHOOT) { pos[i] = MAX_OVERSHOOT; if (vel[i] > 0f) vel[i] = 0f; }
            if (Math.abs(target - pos[i]) > 0.004f || Math.abs(vel[i]) > 0.02f) moving = true;

            float bh = Math.max(minH, pos[i] * maxH);
            float left = x0 + i * (barW + gap);
            rect.set(left, cy - bh / 2f, left + barW, cy + bh / 2f);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
        }
        // terus menggambar selama masih bergerak; berhenti kalau sudah diam (hemat baterai)
        if (!live || moving) postInvalidateOnAnimation();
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
