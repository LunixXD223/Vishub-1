package com.noots.vis;

import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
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
    // Kiri = bass & drum, kanan = vokal (suara bicara/nyanyi sekitar 200 Hz - 4 kHz). Ubah angka di sini untuk menggeser.
    private static final float[][] BAND_HZ = {{40, 100}, {100, 220}, {220, 500}, {500, 1100}, {1100, 2400}, {2400, 4500}};
    private static final float OUTPUT_GAIN = 0.85f;    // "volume" visualizer: makin kecil = batang makin rendah (0.6-1.0)
    // Lantai amplitudo per batang (kiri ke kanan) supaya hening tidak diperbesar jadi noise.
    // Pita tinggi besarnya kecil, jadi lantainya lebih rendah.
    private static final float[] FLOOR_B = {14f, 12f, 8f, 6f, 5f, 5f};
    private static final boolean DEBUG = true;         // cetak nilai pita tiap ~1 detik ke logcat (set false kalau sudah beres)
    private static long lastDebugMs;
    private static final int[][] BANDS = new int[BARS][2]; // bin FFT, dihitung di computeBands()
    private static final float[] PEAK_B = new float[BARS];
    private static final long FAST_MS = 16;           // ~60 kali/detik saat gelombang tampil
    // Penyetelan "nendang" (ubah di sini kalau perlu)
    private static final float PEAK_HALF_LIFE_S = 4f;  // auto-gain lupa puncak lama
    // Per batang (kiri ke kanan). Batang menampilkan NAIK-TURUN, bukan level tetap:
    // bagian yang stabil (rata-rata lambat) dikurangi, sehingga ketukan dan suku kata yang muncul.
    private static final float[] AVG_TAU_MS = {400f, 400f, 500f, 500f, 500f, 500f}; // jendela rata-rata lambat
    private static final float[] REL = {0.80f, 0.75f, 0.65f, 0.65f, 0.65f, 0.65f};  // seberapa banyak bagian stabil dibuang (0-1)
    private static final float[] DECAY_TAU_MS = {70f, 80f, 90f, 90f, 90f, 80f};      // kiri = turun cepat (ketukan rapat)
    private static final float[] ONSET = {1.4f, 1.1f, 0.6f, 0.5f, 0.5f, 0.6f};       // dorongan saat energi naik tiba-tiba
    private static final float[] WEIGHT = {1.1f, 1.05f, 1.0f, 1.0f, 1.05f, 1.0f};
    private static final float ABS_MIX = 0.25f;        // sisakan sedikit level absolut supaya bagian panjang tidak mati total
    private static final long SLOW_MS = 500;
    private static final long IDLE_STOP_MS = 3000;
    private static final int MAX_FAILS = 3;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<View>> VIEWS = new ArrayList<WeakReference<View>>();
    private static final float[] SMOOTH = new float[BARS];
    private static final float[] PREV = new float[BARS];
    private static final float[] AVG = new float[BARS];
    private static long lastReadMs;

    private static volatile boolean active;
    private static boolean looping;
    private static int fails;
    private static int readFails;
    private static Visualizer viz;
    private static byte[] fft;
    private static float peak = 24f;
    private static long lastShownAt;
    private static byte[] lastPushed;      // data terakhir yang dikirim ke view (untuk lewati push kalau sama)
    private static long lastPushMs;
    private static long silentSince;       // sejak kapan semua batang di lantai (musik berhenti)
    private static final long KEEPALIVE_MS = 1000;  // kirim ulang minimal tiap 1 detik meski data sama (untuk view baru)
    private static final long SILENT_AFTER_MS = 1500; // setelah hening segini lama, polling diperlambat
    private static final long SILENT_POLL_MS = 100;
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
        // layar mati: tidak ada yang melihat, jangan polling
        PowerManager pm = shown.get(0).getContext().getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            if (viz != null && now - lastShownAt > IDLE_STOP_MS) stopViz();
            return SLOW_MS;
        }
        lastShownAt = now;
        if (fails >= MAX_FAILS) return SLOW_MS; // menyerah, aliran asli jalan lagi
        if (viz == null && !startViz()) return SLOW_MS;
        byte[] bars = readBars();
        if (bars == null) return FAST_MS;
        // hanya kirim kalau data berubah (atau keepalive), supaya view tidak digambar ulang percuma
        boolean same = lastPushed != null && Arrays.equals(lastPushed, bars);
        if (!same || now - lastPushMs >= KEEPALIVE_MS) {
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
            lastPushed = bars;
            lastPushMs = now;
        }
        // deteksi hening: semua batang di lantai
        boolean floorOnly = true;
        for (byte v : bars) if (v > 7) { floorOnly = false; break; }
        if (floorOnly) {
            if (silentSince == 0) silentSince = now;
        } else {
            silentSince = 0;
        }
        return (silentSince != 0 && now - silentSince > SILENT_AFTER_MS) ? SILENT_POLL_MS : FAST_MS;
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
            Arrays.fill(AVG, 0f);
            Arrays.fill(PEAK_B, 0f);
            Arrays.fill(SMOOTH, 0f);
            Arrays.fill(PREV, 0f);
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
        lastPushed = null;
        silentSince = 0;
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
        byte[] out = new byte[BARS];
        for (int b = 0; b < BARS; b++) {
            float r = raw[b];
            PEAK_B[b] = Math.max(FLOOR_B[b], Math.max(PEAK_B[b] * peakDecay, r));
            // rata-rata lambat = bagian stabil (bass panjang, pad, nada ditahan); dikurangi supaya yang tampil adalah variasinya
            float base = AVG[b] * REL[b];
            float span = Math.max(FLOOR_B[b], PEAK_B[b] - base);
            float rel = Math.min(1f, Math.max(0f, (r - base) / span));
            float abs = Math.min(1f, r / PEAK_B[b]);
            float lvl = rel * (1f - ABS_MIX) + abs * ABS_MIX;
            float onset = Math.min(1f, Math.max(0f, r - PREV[b]) / PEAK_B[b]);
            PREV[b] = r;
            AVG[b] += (r - AVG[b]) * (1f - (float) Math.exp(-dt / AVG_TAU_MS[b]));
            float target = (lvl + onset * ONSET[b]) * 121f * WEIGHT[b] * OUTPUT_GAIN;
            if (target > 121f) target = 121f;
            float decay = (float) Math.exp(-dt / DECAY_TAU_MS[b]);
            // naik langsung, turun mengikuti waktu
            SMOOTH[b] = target > SMOOTH[b] ? target : SMOOTH[b] * decay + target * (1f - decay);
            out[b] = (byte) Math.min(127, 6 + Math.round(SMOOTH[b])); // o6.a: 0..127, negatif = penuh
        }
        if (DEBUG && now - lastDebugMs >= 1000) {
            lastDebugMs = now;
            StringBuilder sb = new StringBuilder("raw/peak/out:");
            for (int b = 0; b < BARS; b++) {
                sb.append(' ').append(Math.round(raw[b])).append('/').append(Math.round(PEAK_B[b])).append('/').append(out[b]);
            }
            Log.d(TAG, sb.toString());
        }
        return out;
    }
}
