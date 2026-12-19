package com.jangyaz.vibeplayer;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;

/** MP3(등 오디오 파일)를 8000Hz 모노 float 배열로 풀어 줌. */
public final class Decoder {

    public static float[] decode(Context ctx, Uri uri, Engine.Progress prog) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(ctx, uri, null);
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) { track = i; fmt = f; break; }
        }
        if (track < 0) { ex.release(); throw new IOException("오디오 트랙 없음"); }
        ex.selectTrack(track);

        long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
        int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int enc = AudioFormat.ENCODING_PCM_16BIT;

        float[] out = new float[(int) Math.max(Engine.SR * 10L, durUs / 1_000_000L * Engine.SR + Engine.SR * 2L)];
        int outN = 0;
        double acc = 0, pos = 0;
        int cnt = 0;

        MediaCodec codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        codec.configure(fmt, null, null, 0);
        codec.start();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inDone = false, outDone = false;
        int guard = 0, lastPct = -1;
        try {
            while (!outDone) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(10_000);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        int n = b == null ? -1 : ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10_000);
                if (oi >= 0) {
                    guard = 0;
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ByteBuffer bb = ob.slice().order(ByteOrder.nativeOrder());
                        double step = (double) Engine.SR / sr;
                        if (enc == AudioFormat.ENCODING_PCM_FLOAT) {
                            FloatBuffer fb = bb.asFloatBuffer();
                            int frames = fb.remaining() / ch;
                            for (int f = 0; f < frames; f++) {
                                float s = 0;
                                for (int c = 0; c < ch; c++) s += fb.get();
                                acc += s / ch; cnt++; pos += step;
                                if (pos >= 1) {
                                    if (outN >= out.length) out = Arrays.copyOf(out, out.length + Engine.SR * 30);
                                    out[outN++] = (float) (acc / cnt); acc = 0; cnt = 0; pos -= 1;
                                }
                            }
                        } else {
                            ShortBuffer sb = bb.asShortBuffer();
                            int frames = sb.remaining() / ch;
                            for (int f = 0; f < frames; f++) {
                                int s = 0;
                                for (int c = 0; c < ch; c++) s += sb.get();
                                acc += s / (32768.0 * ch); cnt++; pos += step;
                                if (pos >= 1) {
                                    if (outN >= out.length) out = Arrays.copyOf(out, out.length + Engine.SR * 30);
                                    out[outN++] = (float) (acc / cnt); acc = 0; cnt = 0; pos -= 1;
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                    if (prog != null && durUs > 0) {
                        int pct = (int) Math.min(100, info.presentationTimeUs * 100 / durUs);
                        if (pct != lastPct) { lastPct = pct; prog.on(pct / 100f); }
                    }
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = Math.max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (inDone && ++guard > 300) {
                    break; // 디코더가 멈춘 경우 (3초)
                }
            }
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release();
            ex.release();
        }
        return Arrays.copyOf(out, outN);
    }

    /** 보컬 분리용: rate Hz 스테레오 16비트로 풀어 줌 → {왼쪽, 오른쪽} (모노 파일이면 둘이 같음) */
    public static short[][] decodeStereo(Context ctx, Uri uri, int rate, Engine.Progress prog) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(ctx, uri, null);
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) { track = i; fmt = f; break; }
        }
        if (track < 0) { ex.release(); throw new IOException("오디오 트랙 없음"); }
        ex.selectTrack(track);

        long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
        int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int enc = AudioFormat.ENCODING_PCM_16BIT;

        int cap = (int) Math.max(rate * 10L, durUs / 1_000_000L * rate + rate * 2L);
        short[] oL = new short[cap], oR = new short[cap];
        int outN = 0;
        double aL = 0, aR = 0, pos = 0;
        int cnt = 0;

        MediaCodec codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        codec.configure(fmt, null, null, 0);
        codec.start();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inDone = false, outDone = false;
        int guard = 0, lastPct = -1;
        try {
            while (!outDone) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(10_000);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        int n = b == null ? -1 : ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10_000);
                if (oi >= 0) {
                    guard = 0;
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ByteBuffer bb = ob.slice().order(ByteOrder.nativeOrder());
                        double step = (double) rate / sr;
                        FloatBuffer fb = enc == AudioFormat.ENCODING_PCM_FLOAT ? bb.asFloatBuffer() : null;
                        ShortBuffer sb = fb == null ? bb.asShortBuffer() : null;
                        int frames = (fb != null ? fb.remaining() : sb.remaining()) / ch;
                        for (int f = 0; f < frames; f++) {
                            double l, r;
                            if (fb != null) {
                                l = fb.get(); r = ch > 1 ? fb.get() : l;
                                for (int c = 2; c < ch; c++) fb.get();
                            } else {
                                l = sb.get() / 32768.0; r = ch > 1 ? sb.get() / 32768.0 : l;
                                for (int c = 2; c < ch; c++) sb.get();
                            }
                            aL += l; aR += r; cnt++; pos += step;
                            if (pos >= 1) {
                                if (outN >= oL.length) {
                                    oL = Arrays.copyOf(oL, oL.length + rate * 30);
                                    oR = Arrays.copyOf(oR, oR.length + rate * 30);
                                }
                                oL[outN] = (short) Math.max(-32767, Math.min(32767, Math.round(aL / cnt * 32767)));
                                oR[outN] = (short) Math.max(-32767, Math.min(32767, Math.round(aR / cnt * 32767)));
                                outN++;
                                aL = 0; aR = 0; cnt = 0; pos -= 1;
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                    if (prog != null && durUs > 0) {
                        int pct = (int) Math.min(100, info.presentationTimeUs * 100 / durUs);
                        if (pct != lastPct) { lastPct = pct; prog.on(pct / 100f); }
                    }
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = Math.max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (inDone && ++guard > 300) {
                    break;
                }
            }
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release();
            ex.release();
        }
        return new short[][]{Arrays.copyOf(oL, outN), Arrays.copyOf(oR, outN)};
    }
}
