package com.jangyaz.vibeplayer;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * 노래 분석 + 진동 파형 생성기 (안드로이드 의존성 없음).
 * 입력: 8000Hz 모노 PCM.
 * - env   : 10ms마다 소리 크기 (저음 강조)
 * - pitch : 20ms마다 멜로디 음높이(Hz, 0 = 없음)
 * - beats : 박자 위치와 세기
 * build(): 1ms 단위 진동 세기(0~255) 파형을 만들어 줌.
 */
public final class Engine {
    public static final int SR = 8000;
    public static final int SONG = 0, FLOW = 1, DEVICE = 2, RING = 3, VOCAL = 4;

    public interface Progress { void on(float f); }

    public float[] env = new float[0];
    public float[] pitch = new float[0];
    public float[] beatT = new float[0];
    public float[] beatS = new float[0];

    // ---------- 필터 ----------
    static final class Biquad {
        double b0, b1, b2, a1, a2, x1, x2, y1, y2;
        static Biquad lowpass(double f, double q) { return make(f, q, true); }
        static Biquad highpass(double f, double q) { return make(f, q, false); }
        static Biquad make(double f, double q, boolean low) {
            Biquad b = new Biquad();
            double w = 2 * Math.PI * f / SR, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
            if (low) { b.b0 = (1 - c) / 2; b.b1 = 1 - c; b.b2 = (1 - c) / 2; }
            else { b.b0 = (1 + c) / 2; b.b1 = -(1 + c); b.b2 = (1 + c) / 2; }
            b.a1 = -2 * c; b.a2 = 1 - al;
            b.b0 /= a0; b.b1 /= a0; b.b2 /= a0; b.a1 /= a0; b.a2 /= a0;
            return b;
        }
        float run(float x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return (float) y;
        }
    }

    static void normalize(float[] a) {
        if (a.length == 0) return;
        float[] s = a.clone();
        Arrays.sort(s);
        float p = s[(int) Math.min(s.length - 1, Math.floor(s.length * 0.97))];
        if (p <= 1e-6f) p = 1;
        for (int i = 0; i < a.length; i++) a[i] = Math.min(1f, a[i] / p);
    }

    // ---------- 분석 ----------
    public void analyze(float[] x, Progress prog) {
        int n = x.length;
        // 1) 크기(env): 저음 65% + 전체 35%
        Biquad lp = Biquad.lowpass(160, 0.8);
        int hop = SR / 100; // 10ms
        int fn = n / hop;
        float[] full = new float[fn], low = new float[fn];
        for (int i = 0; i < fn; i++) {
            double a = 0, b = 0;
            for (int j = 0; j < hop; j++) {
                float v = x[i * hop + j];
                float w = lp.run(v);
                a += v * v; b += w * w;
            }
            full[i] = (float) Math.sqrt(a / hop);
            low[i] = (float) Math.sqrt(b / hop);
        }
        normalize(full); normalize(low);
        env = new float[fn];
        for (int i = 0; i < fn; i++) env[i] = low[i] * 0.65f + full[i] * 0.35f;

        // 2) 박자
        float[] flux = new float[fn];
        for (int i = 1; i < fn; i++)
            flux[i] = Math.max(0, low[i] - low[i - 1]) * 0.7f + Math.max(0, full[i] - full[i - 1]) * 0.3f;
        ArrayList<float[]> bl = new ArrayList<>();
        int last = -99;
        for (int i = 3; i < fn - 3; i++) {
            float m = 0; int c = 0;
            for (int k = Math.max(0, i - 30); k < Math.min(fn, i + 10); k++) { m += flux[k]; c++; }
            m /= Math.max(1, c);
            float f = flux[i];
            if (f > m * 1.6f + 0.02f && f >= flux[i - 1] && f >= flux[i + 1] && i - last >= 9) {
                float pk = 0;
                for (int k = i; k < Math.min(fn, i + 8); k++) pk = Math.max(pk, env[k]);
                bl.add(new float[]{i * 0.01f, Math.min(1f, pk)});
                last = i;
            }
        }
        beatT = new float[bl.size()]; beatS = new float[bl.size()];
        for (int i = 0; i < bl.size(); i++) { beatT[i] = bl.get(i)[0]; beatS[i] = bl.get(i)[1]; }
        if (prog != null) prog.on(0.05f);

        // 3) 멜로디 음높이 (자기상관)
        Biquad hp = Biquad.highpass(90, 0.7), lp2 = Biquad.lowpass(1100, 0.7);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) y[i] = lp2.run(hp.run(x[i]));
        final int PH = 160, W = 400, MINL = 8, MAXL = 100;
        int pn = Math.max(0, (n - W - MAXL - 2) / PH);
        float[] out = new float[pn];
        double[] r = new double[MAXL + 2];
        for (int k = 0; k < pn; k++) {
            int o = k * PH;
            double e0 = 0;
            for (int i = 0; i < W; i++) e0 += y[o + i] * y[o + i];
            if (e0 < 1e-4) { out[k] = 0; continue; }
            for (int L = MINL - 1; L <= MAXL + 1; L++) {
                double s = 0;
                for (int i = 0; i < W; i++) s += y[o + i] * y[o + i + L];
                r[L] = s / e0;
            }
            int L = MINL;
            while (L < MAXL && r[L] > 0) L++;
            double best = -1; int bL = 0;
            for (; L <= MAXL; L++) if (r[L] > best) { best = r[L]; bL = L; }
            if (best > 0.45 && bL > MINL && bL < MAXL) {
                double a = r[bL - 1], b = r[bL], c = r[bL + 1], den = a - 2 * b + c;
                double d = den != 0 ? (a - c) / (2 * den) : 0;
                if (Math.abs(d) >= 1) d = 0;
                out[k] = (float) (SR / (bL + d));
            } else out[k] = 0;
            if (prog != null && k % 500 == 0) prog.on(0.05f + 0.95f * k / Math.max(1, pn));
        }
        pitch = new float[pn];
        for (int k = 0; k < pn; k++) {
            float a = k > 0 ? out[k - 1] : 0, b = out[k], c = k + 1 < pn ? out[k + 1] : 0;
            pitch[k] = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c)); // 3개 중간값
        }
        if (prog != null) prog.on(1f);
    }

    // ---------- 조회 ----------
    public float levelAt(long ms) {
        int i = (int) (ms / 10);
        return i >= 0 && i < env.length ? env[i] : 0;
    }
    public float pitchAt(long ms) {
        int i = (int) (ms / 20);
        return i >= 0 && i < pitch.length ? pitch[i] : 0;
    }
    /** 가장 최근 박자의 세기 (winMs 동안 줄어듦) */
    public float beatAt(long ms, int winMs) {
        float t = ms / 1000f;
        int lo = 0, hi = beatT.length - 1, idx = -1;
        while (lo <= hi) { int m = (lo + hi) >>> 1; if (beatT[m] <= t) { idx = m; lo = m + 1; } else hi = m - 1; }
        if (idx < 0) return 0;
        float age = (t - beatT[idx]) * 1000f;
        if (age > winMs) return 0;
        return beatS[idx] * (1f - age / winMs);
    }
    public static float fold(float f) {
        while (f > 230) f /= 2;
        while (f < 90) f *= 2;
        return f;
    }
    static double onMeasure(double x, double duty) {
        double fl = Math.floor(x);
        return fl * duty + Math.min(x - fl, duty);
    }

    // ---------- 진동 파형 ----------
    public static final class Wave {
        public long[] t; public int[] a; public boolean any;
    }

    /** 10ms 칸 사이를 부드럽게 이어 준 소리 크기 */
    public float levelSmooth(long ms) {
        if (ms < 0) return 0;
        int i = (int) (ms / 10);
        if (i >= env.length) return 0;
        float a = env[i], b = i + 1 < env.length ? env[i + 1] : 0;
        return a + (b - a) * ((ms % 10) / 10f);
    }

    /**
     * startMs부터 lenMs 동안의 진동 파형 (1ms 단위 세기 0~255).
     * - 소리 크기를 부드럽게 따라가고(빨리 켜지고 천천히 꺼짐) 작은 소리도 세게 키워서 끊기지 않게
     * - SONG: 그 위에 멜로디 음높이로 세기를 출렁이게 해서 "웅~" 하는 음정을 냄 (모터는 계속 켜진 채)
     * - FLOW: 음정 없이 노래 크기만 세게
     * - 박자에서는 최대 세기로 "쿵"
     */
    public Wave build(long startMs, int lenMs, int mode, int sens, boolean ampCtl) {
        final double gate = 0.04;
        final double gain = 0.55 + sens * 0.06;      // 세기 10 → 1.15배
        final double floor = 0.35 + sens * 0.045;    // 작은 소리도 이만큼은 세게
        final double aAtt = 1 - Math.exp(-1 / 4.0), aRel = 1 - Math.exp(-1 / 90.0);
        final int WARM = 250; // 앞부분을 미리 계산해서 이어 붙일 때 튀지 않게
        int[] slot = new int[lenMs];
        double s = 0, phase = 0, freq = 0;
        float lastF = 0;
        long holdUntil = Long.MIN_VALUE;
        for (int k = -WARM; k < lenMs; k++) {
            long ms = startMs + k;
            double raw = levelSmooth(ms);
            s += (raw - s) * (raw > s ? aAtt : aRel);
            float bs = beatAt(ms, mode == RING ? 90 : 60);
            double amp = 0;
            if (s > gate || bs > 0.05f) {
                double fade = Math.max(0, Math.min(1, (s - gate) / 0.05));
                if (mode == RING) { // 벨소리: 노래 크기는 중간 세기로, 박자는 쿵! 세게
                    double lvl = (0.35 + 0.35 * Math.sqrt(Math.min(1, s))) * fade;
                    double kick = bs > 0.05f ? 0.6 + 0.4 * bs : 0;
                    amp = Math.min(1, Math.max(lvl, kick) * (0.6 + sens * 0.04));
                } else {
                    double base = sens >= 10 ? fade // 최대: 소리가 있으면 항상 끝까지
                            : Math.min(1, (floor + (1 - floor) * Math.sqrt(Math.min(1, s))) * gain) * fade;
                    if (mode == SONG && ampCtl) {
                        float f0 = pitchAt(ms);
                        if (f0 > 0) { lastF = fold(f0); holdUntil = ms + 120; }
                        float target = ms <= holdUntil ? lastF : 0;
                        if (target > 0) {
                            freq = freq <= 0 ? target : freq + (target - freq) * 0.25; // 음 사이를 미끄러지듯
                            double dph = freq / 1000.0;
                            double sinAvg = (Math.cos(2 * Math.PI * phase) - Math.cos(2 * Math.PI * (phase + dph)))
                                    / (2 * Math.PI * dph);
                            phase = (phase + dph) % 1.0;
                            double depth = sens >= 10 ? 0.2 : 0.55 - sens * 0.03; // 세게 할수록 출렁임은 줄이고 힘은 더
                            base *= 1 - depth * (0.5 - 0.5 * sinAvg);
                        } else freq = 0;
                    }
                    amp = base;
                    if (bs > 0) amp = Math.max(amp, Math.min(1, bs * (0.9 + sens * 0.04)));
                }
            }
            if (k >= 0) {
                int a = (int) Math.round(amp * 255);
                if (!ampCtl) a = mode == RING ? (bs > 0.05f ? 255 : 0) : (amp > 0.3 ? 255 : 0);
                else if (a < 255) a &= ~3; // 비슷한 세기는 묶어서 더 매끄럽게
                slot[k] = Math.max(0, Math.min(255, a));
            }
        }
        // 같은 세기끼리 합치기
        ArrayList<long[]> seg = new ArrayList<>();
        boolean any = false;
        int k = 0;
        while (k < lenMs) {
            int v = slot[k], j = k;
            while (j < lenMs && slot[j] == v) j++;
            seg.add(new long[]{j - k, v});
            if (v > 0) any = true;
            k = j;
        }
        Wave w = new Wave();
        w.t = new long[seg.size()]; w.a = new int[seg.size()];
        for (int i = 0; i < seg.size(); i++) { w.t[i] = seg.get(i)[0]; w.a[i] = (int) seg.get(i)[1]; }
        w.any = any;
        return w;
    }
}
