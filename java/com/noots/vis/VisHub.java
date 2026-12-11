package com.noots.vis;

import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.Looper;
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
    // bin FFT (kapasitas 1024 -> ~47 Hz per bin): bass sampai treble
    private static final int[][] BANDS = {{1, 2}, {3, 5}, {6, 11}, {12, 23}, {24, 59}, {60, 159}};
    private static final long FAST_MS = 50;
    private static final long SLOW_MS = 500;
    private static final long IDLE_STOP_MS = 3000;
    private static final int MAX_FAILS = 3;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<View>> VIEWS = new ArrayList<WeakReference<View>>();
    private static final float[] SMOOTH = new float[BARS];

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

    private static void stopViz() {
        active = false;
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
        // auto-gain; lantai 24 supaya hening tidak diperbesar jadi noise
        peak = Math.max(24f, Math.max(peak * 0.995f, maxRaw));
        byte[] out = new byte[BARS];
        for (int b = 0; b < BARS; b++) {
            float lvl = (float) Math.sqrt(raw[b] / peak);
            float target = lvl * 121f;
            SMOOTH[b] = target > SMOOTH[b] ? target : SMOOTH[b] * 0.82f + target * 0.18f;
            out[b] = (byte) Math.min(127, 6 + Math.round(SMOOTH[b])); // o6.a: 0..127, negatif = penuh
        }
        return out;
    }
}
