package com.noots.vis;

import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Menyuapi view gelombang (o6.a / ReflectVisualizeView) dengan FFT audio asli.
 * Log: logcat -s VisHub
 */
public final class VisHub {
    private static final String TAG = "VisHub";
    private static final int BARS = 6;
    // Pita (Hz), kiri ke kanan: kick/sub, bass, low-mid (body snare), vokal bawah, vokal, presence/hi-hat.
    // Kiri = bass & drum, kanan = vokal. Ubah angka di sini untuk menggeser.
    private static final float[][] BAND_HZ = {{40, 90}, {90, 200}, {200, 450}, {450, 1000}, {1000, 2200}, {2200, 5000}};
    // Musik lemah di frekuensi tinggi; makin kecil = batang kanan makin sensitif.
    private static final float[] TILT = {1.0f, 0.9f, 0.8f, 0.7f, 0.6f, 0.5f};
    private static final float OUTPUT_GAIN = 0.8f;     // "volume" visualizer: makin kecil = batang makin rendah (0.6-1.0)
    private static final float MIN_REF_FRAC = 0.8f;    // cegah batang penuh terus: acuan minimal = 80% puncak pita itu sendiri
    private static final float FLOOR = 14f;            // lantai amplitudo supaya hening tidak diperbesar
    private static final int[][] BANDS = new int[BARS][2]; // bin FFT, dihitung di computeBands()
    private static final float[] PEAK_B = new float[BARS];
    private static final long FAST_MS = 16;           // ~60 kali/detik saat gelombang tampil
    // Penyetelan "nendang" (ubah di sini kalau perlu)
    private static final float GAMMA = 1.0f;           // <1 = batang lemah ikut naik; >1 = kontras lebih tajam
    private static final float ONSET_BOOST = 1.0f;     // dorongan ekstra saat energi naik tiba-tiba (bass masuk)
    private static final float DECAY_TAU_MS = 100f;    // makin kecil = turun makin cepat
    private static final float PEAK_HALF_LIFE_S = 4f;  // auto-gain lupa puncak lama
    private static final float[] WEIGHT = {1.15f, 1.05f, 1.0f, 1.0f, 1.05f, 1.05f}; // bass dan vokal sedikit diperkuat
    private static final long SLOW_MS = 500;
    private static final long IDLE_STOP_MS = 3000;
    private static final int MAX_FAILS = 3;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<View>> VIEWS = new ArrayList<WeakReference<View>>();
    private static final float[] SMOOTH = new float[BARS];
    private static final float[] PREV = new float[BARS];
    private static long lastReadMs;

    private static volatile boolean active;
    private static boolean looping;
    private static int fails;
    private static int readFails;
    private static Visualizer viz;
    private static byte[] fft;
    private static float peak = 24f;
    private static long lastShownAt;
    private static Method pushM;
    private static Class<?> pushC;

    private VisHub() {}

    /** Dipanggil dari konstruktor o6.a. Hanya menyimpan WeakReference. */
    public static void register(final View v) {
        H.post(new Runnable() {
            @Override public void run() {
                synchronized (VIEWS) { VIEWS.add(new WeakReference<View>(v)); }
                if (!looping) {
                    looping = true;
                    H.post(TICK);
                }
            }
        });
    }

    /** true selama Visualizer jalan; saat itu o6.a.b() (aliran palsu) diabaikan. */
    public static boolean isActive() {
        return active;
    }

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            long next = SLOW_MS;
            try {
                next = step();
            } catch (Throwable t) {
                Log.w(TAG, "step failed", t);
                stopViz();
            }
            if (looping) H.postDelayed(this, next);
        }
    };

    private static long step() throws Exception {
        List<View> shown = new ArrayList<View>();
        boolean empty;
        synchronized (VIEWS) {
            Iterator<WeakReference<View>> it = VIEWS.iterator();
            while (it.hasNext()) {
                View v = it.next().get();
                if (v == null) { it.remove(); continue; }
                if (v.isAttachedToWindow() && v.isShown()) shown.add(v);
            }
            empty = VIEWS.isEmpty();
        }
        if (empty) {
            looping = false;
            stopViz();
            return SLOW_MS;
        }
        long now = System.currentTimeMillis();
        if (shown.isEmpty()) {
            if (viz != null && now - lastShownAt > IDLE_STOP_MS) stopViz();
            return SLOW_MS;
        }
        lastShownAt = now;
        if (fails >= MAX_FAILS) return SLOW_MS; // menyerah, aliran asli jalan lagi
        if (viz == null && !startViz()) return SLOW_MS;
        byte[] bars = readBars();
        if (bars == null) return FAST_MS;
        for (View v : shown) {
            try {
                push(v, bars);
            } catch (Throwable t) {
                Log.e(TAG, "push gagal (method x tidak ada?)", t);
                fails = MAX_FAILS;
                stopViz();
                return SLOW_MS;
            }
        }
        return FAST_MS;
    }

    private static void push(View v, byte[] data) throws Exception {
        Class<?> c = v.getClass();
        if (pushC != c) {
            pushM = c.getMethod("x", byte[].class);
            pushC = c;
        }
        pushM.invoke(v, (Object) data);
    }

    private static boolean startViz() {
        try {
            Visualizer v = new Visualizer(0);
            int cap = Math.min(1024, Visualizer.getCaptureSizeRange()[1]);
            v.setCaptureSize(cap);
            int srMilli = v.getSamplingRate(); // milliHertz
            computeBands(cap, (srMilli > 0 ? srMilli : 48000000) / 1000f);
            v.setEnabled(true);
            viz = v;
            fft = new byte[cap];
            readFails = 0;
            active = true;
            Log.i(TAG, "Visualizer jalan, captureSize=" + cap);
            return true;
        } catch (Throwable t) {
            fails++;
            active = false;
            Log.w(TAG, "Visualizer gagal (" + fails + "/" + MAX_FAILS + ")", t);
            return false;
        }
    }

    private static void computeBands(int cap, float srHz) {
        float binHz = srHz / cap;
        int maxBin = cap / 2 - 1;
        int prevHi = 0;
        for (int b = 0; b < BARS; b++) {
            int lo = Math.max(prevHi + 1, Math.round(BAND_HZ[b][0] / binHz));
            lo = Math.min(lo, maxBin);
            int hi = Math.min(maxBin, Math.max(lo, Math.round(BAND_HZ[b][1] / binHz)));
            BANDS[b][0] = lo;
            BANDS[b][1] = hi;
            prevHi = hi;
        }
        StringBuilder sb = new StringBuilder("bin per pita (binHz=").append(binHz).append("):");
        for (int b = 0; b < BARS; b++) sb.append(' ').append(BANDS[b][0]).append('-').append(BANDS[b][1]);
        Log.i(TAG, sb.toString());
    }

    private static void stopViz() {
        active = false;
        lastReadMs = 0;
        Visualizer v = viz;
        viz = null;
        if (v != null) {
            try { v.setEnabled(false); } catch (Throwable ignored) {}
            try { v.release(); } catch (Throwable ignored) {}
            Log.i(TAG, "Visualizer berhenti");
        }
    }

    private static byte[] readBars() {
        Visualizer v = viz;
        if (v == null) return null;
        int st = v.getFft(fft);
        if (st != Visualizer.SUCCESS) {
            if (++readFails > 20) {
                Log.w(TAG, "getFft terus gagal, status=" + st);
                fails++;
                stopViz();
            }
            return null;
        }
        readFails = 0;
        float[] raw = new float[BARS];
        float maxRaw = 0f;
        int maxBin = fft.length / 2 - 1;
        for (int b = 0; b < BARS; b++) {
            float m = 0f;
            int hi = Math.min(BANDS[b][1], maxBin);
            for (int k = BANDS[b][0]; k <= hi; k++) {
                float re = fft[2 * k];
                float im = fft[2 * k + 1];
                float mag = (float) Math.sqrt(re * re + im * im);
                if (mag > m) m = mag;
            }
            raw[b] = m;
            if (m > maxRaw) maxRaw = m;
        }
        long now = SystemClock.uptimeMillis();
        float dt = lastReadMs == 0 ? 16f : Math.min(100f, (float) (now - lastReadMs));
        lastReadMs = now;
        // auto-gain berbasis waktu; lantai 24 supaya hening tidak diperbesar jadi noise
        float peakDecay = (float) Math.pow(0.5, dt / (PEAK_HALF_LIFE_S * 1000f));
        peak = Math.max(24f, Math.max(peak * peakDecay, maxRaw));
        float decay = (float) Math.exp(-dt / DECAY_TAU_MS);
        byte[] out = new byte[BARS];
        for (int b = 0; b < BARS; b++) {
            PEAK_B[b] = Math.max(FLOOR, Math.max(PEAK_B[b] * peakDecay, raw[b]));
            float ref = Math.max(FLOOR, Math.max(PEAK_B[b] * MIN_REF_FRAC, (float) Math.sqrt(PEAK_B[b] * peak * TILT[b])));
            float lvl = (float) Math.pow(Math.min(1f, raw[b] / ref), GAMMA);
            float onset = Math.min(1f, Math.max(0f, raw[b] - PREV[b]) / ref);
            PREV[b] = raw[b];
            float target = (lvl + onset * ONSET_BOOST) * 121f * WEIGHT[b] * OUTPUT_GAIN;
            if (target > 121f) target = 121f;
            // naik langsung, turun mengikuti waktu
            SMOOTH[b] = target > SMOOTH[b] ? target : SMOOTH[b] * decay + target * (1f - decay);
            out[b] = (byte) Math.min(127, 6 + Math.round(SMOOTH[b])); // o6.a: 0..127, negatif = penuh
        }
        return out;
    }
}
