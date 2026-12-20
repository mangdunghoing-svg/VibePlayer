package com.jangyaz.vibeplayer;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.audiofx.HapticGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import java.io.File;

/** 재생과 진동을 맡는 곳. 화면을 꺼도(백그라운드) 계속 돌아가도록 앱 전체에서 하나만 씀. */
public final class Core {
    static Core I;

    static synchronized Core get(Context c) {
        if (I == null) I = new Core(c.getApplicationContext());
        return I;
    }

    interface Listener { void onChanged(); }

    static final int CHUNK = 2600, EVERY = 2000;

    final Context app;
    final Handler h = new Handler(Looper.getMainLooper());
    Engine engine;
    MediaPlayer player;
    Vibrator vib;
    boolean ampCtl, hgOk, sound, loading, repeat;
    Object hg; // HapticGenerator (안드로이드 12 이상)
    int mode, sens;
    Uri uri;
    String name;
    String label = "노래를 골라 주세요";
    Listener listener;

    // ---------- 보컬 변환: 노래에서 뽑은 보컬만 따로 틀고, 기기 변환(HapticGenerator)이 그걸 진동으로 바꿈 ----------
    MediaPlayer vplayer;
    Object vhg;
    boolean vocalBusy;
    String vocalMsg = "";
    int vocalSkip;
    Uri vocalFail;

    // ---------- 진동 루프: 2초마다 앞으로 2.6초 분량 파형을 보냄 ----------
    final Runnable vibLoop = new Runnable() {
        @Override public void run() {
            if (!isPlaying()) return;
            if (mode == Engine.VOCAL) syncVocal();
            else if (mode != Engine.DEVICE && engine != null && vib != null) {
                Engine.Wave w = engine.build(nowMs(), CHUNK, mode, sens, ampCtl);
                if (w.any) {
                    try {
                        VibrationEffect e = VibrationEffect.createWaveform(w.t, w.a, -1);
                        if (Build.VERSION.SDK_INT >= 33)
                            vib.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA));
                        else
                            vib.vibrate(e, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build());
                    } catch (Exception ignored) {}
                } else vib.cancel();
            }
            h.postDelayed(this, EVERY);
        }
    };

    private Core(Context c) {
        app = c;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = c.getSystemService(VibratorManager.class);
            vib = vm != null ? vm.getDefaultVibrator() : null;
        } else vib = c.getSystemService(Vibrator.class);
        ampCtl = vib != null && vib.hasAmplitudeControl();
        hgOk = Build.VERSION.SDK_INT >= 31 && Hg.available();
        SharedPreferences sp = prefs();
        sens = sp.getInt("sens3", 10);
        mode = sp.getInt("mode", Engine.SONG);
        sound = sp.getBoolean("sound", false);
        repeat = sp.getBoolean("repeat", false);
        if ((mode == Engine.DEVICE || mode == Engine.VOCAL) && !hgOk) mode = Engine.SONG;
    }

    SharedPreferences prefs() { return app.getSharedPreferences("vp", Context.MODE_PRIVATE); }

    void save() {
        prefs().edit().putInt("sens3", sens).putInt("mode", mode).putBoolean("sound", sound).putBoolean("repeat", repeat).apply();
    }

    boolean isPlaying() {
        try { return player != null && player.isPlaying(); } catch (Exception e) { return false; }
    }

    void changed() {
        if (listener != null) listener.onChanged();
        PlayService.refresh(app);
    }

    void setLabel(String s) {
        label = s;
        if (listener != null) listener.onChanged();
    }

    // ---------- 노래 불러오기 ----------
    void load(final Uri u, final String nm) {
        if (loading) return;
        loading = true;
        pause();
        release();
        releaseVocal();
        vocalFail = null;
        vocalMsg = "";
        engine = null;
        uri = u;
        name = nm;
        setLabel("노래 읽는 중…");
        changed();
        new Thread(() -> {
            try {
                float[] x = Decoder.decode(app, u, f -> h.post(() -> setLabel("노래 읽는 중 " + Math.round(f * 100) + "%")));
                Engine e = new Engine();
                e.analyze(x, f -> h.post(() -> setLabel("멜로디 분석 중 " + Math.round(f * 100) + "%")));
                h.post(() -> {
                    loading = false;
                    engine = e;
                    setLabel(prepare(u) ? "▶ 를 눌러 재생하세요" : "이 파일은 재생할 수 없어요");
                    if (mode == Engine.VOCAL) ensureVocal();
                    changed();
                });
            } catch (Throwable t) {
                h.post(() -> {
                    loading = false;
                    name = null;
                    uri = null;
                    setLabel("이 파일을 읽지 못했어요. 다른 MP3로 해 보세요");
                    changed();
                });
            }
        }).start();
    }

    boolean prepare(Uri u) {
        try {
            player = new MediaPlayer();
            AudioAttributes.Builder ab = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC);
            if (Build.VERSION.SDK_INT >= 29) ab.setHapticChannelsMuted(false);
            player.setAudioAttributes(ab.build());
            player.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK); // 화면 꺼져도 계속
            player.setDataSource(app, u);
            player.prepare();
            applyVolume();
            player.setOnCompletionListener(mp -> {
                if (repeat && restart()) return; // 반복 재생: 처음부터 다시
                pause();
                setLabel("끝! 다시 들으려면 ▶");
            });
            applyHg();
            return true;
        } catch (Exception e) {
            release();
            return false;
        }
    }

    // ---------- 재생 조작 ----------
    void play() {
        if (player == null || loading || isPlaying()) return;
        player.start();
        startVocal();
        h.removeCallbacks(vibLoop);
        h.post(vibLoop);
        try { app.startForegroundService(new Intent(app, PlayService.class)); } catch (Exception ignored) {}
        changed();
    }

    void pause() {
        h.removeCallbacks(vibLoop);
        if (isPlaying()) player.pause();
        pauseVocal();
        if (vib != null) vib.cancel();
        changed();
    }

    void toggle() {
        if (isPlaying()) pause(); else play();
    }

    void seek(int ms) {
        if (player == null) return;
        player.seekTo(ms);
        if (vplayer != null) {
            try { vplayer.seekTo(ms, MediaPlayer.SEEK_CLOSEST); } catch (Exception ignored) {}
            vocalSkip = 1;
        }
        if (isPlaying()) { h.removeCallbacks(vibLoop); h.postDelayed(vibLoop, 80); }
    }

    void kick() {
        if (isPlaying()) {
            h.removeCallbacks(vibLoop);
            if ((mode == Engine.DEVICE || mode == Engine.VOCAL) && vib != null) vib.cancel();
            h.post(vibLoop);
        }
    }

    void setMode(int m) {
        if ((m == Engine.DEVICE || m == Engine.VOCAL) && !hgOk) return;
        mode = m;
        applyHg();
        if (m == Engine.VOCAL) { ensureVocal(); startVocal(); } else pauseVocal();
        applyVolume();
        save();
        kick();
        changed();
    }

    void setSens(int s) { sens = s; save(); kick(); }

    void setSound(boolean s) { sound = s; applyVolume(); save(); }

    void setRepeat(boolean r) { repeat = r; save(); changed(); }

    /** 노래가 끝났을 때 처음부터 다시 (진동·보컬도 같이 처음으로) */
    boolean restart() {
        try {
            player.seekTo(0);
            player.start();
            if (vplayer != null) {
                try { vplayer.seekTo(0, MediaPlayer.SEEK_CLOSEST); } catch (Exception ignored) {}
            }
            startVocal();
            kick();
            changed();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    void applyVolume() {
        boolean voc = mode == Engine.VOCAL && vplayer != null;
        if (player != null) {
            float v = sound ? (voc ? 0.7f : 1f) : 0f; // 보컬 변환일 땐 보컬이 겹쳐 들리니 원곡을 조금 줄임
            player.setVolume(v, v);
        }
        if (vplayer != null) {
            float v = sound ? 1f : 0f; // 기기 변환과 똑같이: 소리를 켜야 잘 됨
            vplayer.setVolume(v, v);
        }
    }

    // ---------- 보컬 변환 ----------
    File vocalFile(Uri u) {
        return new File(app.getFilesDir(), "vocal_" + Integer.toHexString(u.toString().hashCode()) + "_v1.wav");
    }

    /** 이 노래의 보컬 파일이 없으면 만들고(처음 한 번만), 있으면 바로 준비 */
    void ensureVocal() {
        if (vplayer != null || vocalBusy || uri == null || loading || !hgOk || uri.equals(vocalFail)) return;
        final Uri u = uri;
        final File f = vocalFile(u);
        if (f.length() > 1000) { prepareVocal(f); return; }
        vocalBusy = true;
        vocalMsg = "🗣 보컬 찾는 중 0%";
        changed();
        new Thread(() -> {
            String err = null;
            try {
                short[][] st = Decoder.decodeStereo(app, u, Vocal.SR, p -> h.post(() -> vocalProgress("🗣 노래 읽는 중 " + Math.round(p * 100) + "%")));
                short[] v = Vocal.separate(st[0], st[1], p -> h.post(() -> vocalProgress("🗣 보컬 뽑는 중 " + Math.round(p * 100) + "%")));
                st = null;
                File tmp = new File(app.getFilesDir(), "vocal_tmp.wav");
                Vocal.writeWav(tmp, v, Vocal.SR);
                File[] old = app.getFilesDir().listFiles();
                if (old != null) for (File o : old) if (o.getName().startsWith("vocal_") && !o.equals(tmp)) o.delete();
                if (!tmp.renameTo(f)) err = "보컬 파일을 저장하지 못했어요";
            } catch (OutOfMemoryError e) {
                err = "노래가 너무 길어서 보컬을 뽑지 못했어요";
            } catch (Throwable t) {
                err = "보컬을 뽑지 못했어요";
            }
            final String e2 = err;
            h.post(() -> {
                vocalBusy = false;
                if (e2 != null) { vocalFail = u; vocalMsg = "⚠ " + e2; changed(); return; }
                vocalMsg = "";
                if (u.equals(uri) && mode == Engine.VOCAL) { prepareVocal(f); startVocal(); }
                changed();
            });
        }).start();
    }

    void vocalProgress(String s) {
        vocalMsg = s;
        if (listener != null) listener.onChanged();
    }

    void prepareVocal(File f) {
        try {
            MediaPlayer p = new MediaPlayer();
            AudioAttributes.Builder ab = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC);
            if (Build.VERSION.SDK_INT >= 29) ab.setHapticChannelsMuted(false);
            p.setAudioAttributes(ab.build());
            p.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK);
            p.setDataSource(f.getPath());
            p.prepare();
            vplayer = p;
            if (Build.VERSION.SDK_INT >= 31) vhg = Hg.create(p.getAudioSessionId());
            applyVolume();
        } catch (Exception e) {
            releaseVocal();
            f.delete();
            vocalFail = uri;
            vocalMsg = "⚠ 보컬 파일을 틀지 못했어요";
        }
    }

    void startVocal() {
        if (vplayer == null || mode != Engine.VOCAL || !isPlaying()) return;
        try {
            vplayer.seekTo(player.getCurrentPosition(), MediaPlayer.SEEK_CLOSEST);
            if (!vplayer.isPlaying()) vplayer.start();
            vocalSkip = 1;
        } catch (Exception ignored) {}
    }

    void pauseVocal() {
        try { if (vplayer != null && vplayer.isPlaying()) vplayer.pause(); } catch (Exception ignored) {}
    }

    /** 원곡과 보컬이 어긋나면(0.05초 넘게) 보컬을 다시 맞춤 */
    void syncVocal() {
        if (vplayer == null) { ensureVocal(); return; }
        try {
            if (!vplayer.isPlaying()) { startVocal(); return; }
            if (vocalSkip > 0) { vocalSkip--; return; }
            int a = player.getCurrentPosition(), b = vplayer.getCurrentPosition();
            if (Math.abs(a - b) > 50) {
                vplayer.seekTo(a + 15, MediaPlayer.SEEK_CLOSEST);
                vocalSkip = 1;
            }
        } catch (Exception ignored) {}
    }

    void releaseVocal() {
        if (vhg != null && Build.VERSION.SDK_INT >= 31) { Hg.release(vhg); vhg = null; }
        if (vplayer != null) {
            try { vplayer.release(); } catch (Exception ignored) {}
            vplayer = null;
        }
    }

    void applyHg() {
        if (Build.VERSION.SDK_INT < 31) return;
        if (mode == Engine.DEVICE && player != null && hgOk) {
            if (hg == null) hg = Hg.create(player.getAudioSessionId());
        } else if (hg != null) {
            Hg.release(hg);
            hg = null;
        }
    }

    void release() {
        if (hg != null && Build.VERSION.SDK_INT >= 31) { Hg.release(hg); hg = null; }
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    int duration() {
        try { return player != null ? player.getDuration() : 0; } catch (Exception e) { return 0; }
    }

    long nowMs() {
        if (player == null) return 0;
        int cp;
        try { cp = player.getCurrentPosition(); } catch (Exception e) { return 0; }
        try {
            MediaTimestamp ts = player.getTimestamp();
            if (ts != null && ts.getMediaClockRate() > 0) {
                long anchorNs = Build.VERSION.SDK_INT >= 29 ? ts.getAnchorSystemNanoTime() : oldAnchor(ts);
                long ms = ts.getAnchorMediaTimeUs() / 1000
                        + (long) ((System.nanoTime() - anchorNs) / 1e6 * ts.getMediaClockRate());
                if (Math.abs(ms - cp) < 400) return ms;
            }
        } catch (Throwable ignored) {}
        return cp;
    }

    @SuppressWarnings("deprecation")
    static long oldAnchor(MediaTimestamp ts) { return ts.getAnchorSytemNanoTime(); }

    /** 안드로이드 12 이상에서만 불러오는 HapticGenerator 도우미 */
    static final class Hg {
        static boolean available() {
            try { return HapticGenerator.isAvailable(); } catch (Throwable t) { return false; }
        }
        static Object create(int session) {
            try {
                HapticGenerator g = HapticGenerator.create(session);
                g.setEnabled(true);
                return g;
            } catch (Throwable t) { return null; }
        }
        static void release(Object o) {
            try { ((HapticGenerator) o).release(); } catch (Throwable ignored) {}
        }
    }
}
