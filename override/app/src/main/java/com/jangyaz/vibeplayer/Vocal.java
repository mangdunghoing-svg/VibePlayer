package com.jangyaz.vibeplayer;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * 노래에서 보컬만 뽑아내기 (안드로이드 의존성 없음).
 * 1) 가운데 소리만 남김 — 보컬은 보통 왼쪽·오른쪽에 똑같이 들어 있음
 * 2) 길게 이어지는 소리만 남김 — 드럼처럼 '탁' 하고 끝나는 소리는 뺌 (HPSS)
 * 3) 보컬 음역(약 180Hz~5kHz)만 남김 — 베이스·킥 드럼·심벌 제거
 * 4) 작은 목소리도 세게 들리도록 크기를 고르게
 */
public final class Vocal {
    public static final int SR = 16000, N = 1024, HOP = 256, HB = N / 2 + 1, MED = 8; // 중간값 창: ±8

    public static short[] separate(short[] L, short[] R, Engine.Progress prog) {
        int n = L.length;
        int frames = n / HOP + 4;
        float[] out = new float[n + N];
        float[] win = new float[N];
        for (int i = 0; i < N; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        float[] band = new float[HB];
        for (int k = 0; k < HB; k++) {
            double f = (double) k * SR / N;
            double g;
            if (f < 150) g = 0;
            else if (f < 260) g = (f - 150) / 110;
            else if (f < 3500) g = 1;
            else if (f < 6000) g = (6000 - f) / 2500;
            else g = 0;
            band[k] = (float) g;
        }
        final int RING = 2 * MED + 1;
        float[][] pm = new float[RING][HB];    // 가운데 소리 크기
        float[][] yr = new float[RING][HB];    // 가운데 소리 (실수부)
        float[][] yi = new float[RING][HB];    // 가운데 소리 (허수부)
        double[] lr = new double[N], li = new double[N], rr = new double[N], ri = new double[N];
        double[] or = new double[N], oi = new double[N];
        float[] tmp = new float[RING];
        float[] tmpf = new float[2 * MED + 1];

        for (int t = 0; t < frames + MED; t++) {
            int slot = t % RING;
            if (t < frames) {
                int o = t * HOP - N / 2;
                for (int i = 0; i < N; i++) {
                    int j = o + i;
                    double a = (j >= 0 && j < n) ? L[j] / 32768.0 : 0;
                    double b = (j >= 0 && j < n) ? R[j] / 32768.0 : 0;
                    lr[i] = a * win[i]; li[i] = 0;
                    rr[i] = b * win[i]; ri[i] = 0;
                }
                fft(lr, li, false);
                fft(rr, ri, false);
                for (int k = 0; k < HB; k++) {
                    double pl = lr[k] * lr[k] + li[k] * li[k], pr = rr[k] * rr[k] + ri[k] * ri[k];
                    double cross = lr[k] * rr[k] + li[k] * ri[k]; // Re(L * conj(R))
                    double sim = (pl + pr) > 1e-12 ? 2 * cross / (pl + pr) : 0; // 1 = 정가운데
                    double c = sim > 0 ? sim * sim * sim : 0;
                    double mr = (lr[k] + rr[k]) * 0.5 * c, mi = (li[k] + ri[k]) * 0.5 * c;
                    yr[slot][k] = (float) mr;
                    yi[slot][k] = (float) mi;
                    pm[slot][k] = (float) Math.sqrt(mr * mr + mi * mi);
                }
            } else {
                java.util.Arrays.fill(pm[slot], 0);
                java.util.Arrays.fill(yr[slot], 0);
                java.util.Arrays.fill(yi[slot], 0);
            }
            int tc = t - MED; // 지금 처리할 프레임 (앞뒤 MED개를 봐야 해서 늦게 처리)
            if (tc < 0) continue;
            int cs = tc % RING;
            for (int k = 0; k < HB; k++) {
                float g = band[k];
                if (g <= 0) { or[k] = 0; oi[k] = 0; continue; }
                for (int q = 0; q < RING; q++) tmp[q] = pm[q][k];
                float harm = median(tmp, RING);
                int m = 0;
                for (int kk = k - MED; kk <= k + MED; kk++) tmpf[m++] = (kk >= 0 && kk < HB) ? pm[cs][kk] : 0;
                float perc = median(tmpf, m);
                float h2 = harm * harm, p2 = perc * perc;
                float hm = (h2 + p2) > 1e-20f ? h2 / (h2 + p2) : 0;
                or[k] = yr[cs][k] * hm * g;
                oi[k] = yi[cs][k] * hm * g;
            }
            for (int k = HB; k < N; k++) { or[k] = or[N - k]; oi[k] = -oi[N - k]; }
            fft(or, oi, true);
            int o = tc * HOP - N / 2;
            for (int i = 0; i < N; i++) {
                int j = o + i;
                if (j >= 0 && j < out.length) out[j] += (float) (or[i] * 0.5); // 한 창 75% 겹침 → 합 2
            }
            if (prog != null && tc % 400 == 0) prog.on(Math.min(1f, tc / (float) frames));
        }

        // 작은 목소리도 세게: 20ms 크기로 나눠서 고르게
        int win20 = SR / 50;
        float[] env = new float[n];
        double acc = 0;
        for (int i = 0; i < n; i++) {
            acc += out[i] * out[i];
            if (i >= win20) acc -= out[i - win20] * out[i - win20];
            env[i] = (float) Math.sqrt(Math.max(0, acc) / win20);
        }
        float envMax = 0;
        for (int i = 0; i < n; i++) envMax = Math.max(envMax, env[i]);
        float floor = envMax * 0.05f + 1e-6f;
        float peak = 0;
        for (int i = 0; i < n; i++) {
            int c = Math.min(n - 1, i + win20 / 2);
            float e = Math.max(env[c], floor);
            out[i] = out[i] / (float) Math.pow(e, 0.6);
            peak = Math.max(peak, Math.abs(out[i]));
        }
        short[] res = new short[n];
        float sc = peak > 0 ? 30000f / peak : 0;
        for (int i = 0; i < n; i++) res[i] = (short) Math.max(-32767, Math.min(32767, Math.round(out[i] * sc)));
        if (prog != null) prog.on(1f);
        return res;
    }

    static float median(float[] a, int n) {
        float[] b = a; // 작은 배열이라 제자리 삽입 정렬
        for (int i = 1; i < n; i++) {
            float v = b[i];
            int j = i - 1;
            while (j >= 0 && b[j] > v) { b[j + 1] = b[j]; j--; }
            b[j + 1] = v;
        }
        return b[n / 2];
    }

    /** 제자리 FFT (n은 2의 거듭제곱). inverse면 1/n까지 곱함 */
    static void fft(double[] re, double[] im, boolean inverse) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = 2 * Math.PI / len * (inverse ? 1 : -1);
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = i + k + len / 2;
                    double xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    double nr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = nr;
                }
            }
        }
        if (inverse) for (int i = 0; i < n; i++) { re[i] /= n; im[i] /= n; }
    }

    /** 16비트 모노 WAV로 저장 */
    public static void writeWav(File f, short[] pcm, int sr) throws IOException {
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            int dataLen = pcm.length * 2;
            d.writeBytes("RIFF"); d.writeInt(Integer.reverseBytes(36 + dataLen)); d.writeBytes("WAVE");
            d.writeBytes("fmt "); d.writeInt(Integer.reverseBytes(16));
            d.writeShort(Short.reverseBytes((short) 1)); d.writeShort(Short.reverseBytes((short) 1));
            d.writeInt(Integer.reverseBytes(sr)); d.writeInt(Integer.reverseBytes(sr * 2));
            d.writeShort(Short.reverseBytes((short) 2)); d.writeShort(Short.reverseBytes((short) 16));
            d.writeBytes("data"); d.writeInt(Integer.reverseBytes(dataLen));
            for (short s : pcm) d.writeShort(Short.reverseBytes(s));
        }
    }
}
