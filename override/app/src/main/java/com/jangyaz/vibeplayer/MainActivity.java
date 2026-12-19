package com.jangyaz.vibeplayer;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaTimestamp;
import android.media.audiofx.HapticGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {
    static final int REQ_PICK = 7;
    static final int BG = 0xFF150C24, PANEL = 0xFF221538, INK = 0xFFF4EEFF, MUTE = 0xFFA796C4,
            ACC = 0xFFFF3D7F, SUP = 0xFF7C4DFF;
    static final int CHUNK = 2600, EVERY = 2000;
    static final String[] NOTE = {"도", "도#", "레", "레#", "미", "파", "파#", "솔", "솔#", "라", "라#", "시"};

    Engine engine;
    MediaPlayer player;
    Vibrator vib;
    boolean ampCtl, hgOk;
    Object hg; // HapticGenerator (안드로이드 12 이상)
    int mode = Engine.SONG, sens = 10;
    boolean sound = false, userSeeking = false, loading = false;
    int lastBeatIdx = -1;

    PulseView pulse;
    TextView fname, cur, dur, sensLabel, motorInfo;
    Button play;
    SeekBar seek;
    Button[] modeBtn = new Button[3];
    Switch soundSw;
    final Handler h = new Handler(Looper.getMainLooper());

    // ---------- 진동 루프: 2초마다 앞으로 2.6초 분량 파형을 보냄 (끊김 최소화) ----------
    final Runnable vibLoop = new Runnable() {
        @Override public void run() {
            if (player == null || !player.isPlaying()) return;
            if (mode != Engine.DEVICE && engine != null && vib != null) {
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

    // ---------- 화면 갱신 ----------
    final Runnable uiLoop = new Runnable() {
        @Override public void run() {
            updateVisual();
            h.postDelayed(this, 33);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = getSystemService(VibratorManager.class);
            vib = vm != null ? vm.getDefaultVibrator() : null;
        } else vib = getSystemService(Vibrator.class);
        ampCtl = vib != null && vib.hasAmplitudeControl();
        hgOk = Build.VERSION.SDK_INT >= 31 && Hg.available();

        SharedPreferences sp = getSharedPreferences("vp", MODE_PRIVATE);
        sens = sp.getInt("sens3", 10);
        mode = sp.getInt("mode", Engine.SONG);
        sound = sp.getBoolean("sound", false);
        if (mode == Engine.DEVICE && !hgOk) mode = Engine.SONG;

        buildUi();
        h.post(uiLoop);

        Intent it = getIntent();
        if (it != null && Intent.ACTION_VIEW.equals(it.getAction()) && it.getData() != null) load(it.getData());
    }

    @Override
    protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        if (it != null && it.getData() != null) load(it.getData());
    }

    // ---------- UI ----------
    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    Button button(String s, int bg, int fg) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setTextColor(fg);
        bt.setTextSize(15);
        bt.setBackground(round(bg, 14));
        bt.setStateListAnimator(null);
        bt.setMinHeight(dp(48));
        return bt;
    }

    LinearLayout.LayoutParams lp(int w, int hgt, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, hgt);
        l.topMargin = dp(top);
        return l;
    }

    void buildUi() {
        final int M = LinearLayout.LayoutParams.MATCH_PARENT, W = LinearLayout.LayoutParams.WRAP_CONTENT;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(24), dp(18), dp(32));
        sv.addView(col);

        col.addView(text("진동 플레이어", 32, INK, true));
        col.addView(text("스위치 2 조이콘처럼, 진동 모터로 노래를 들려줘요", 15, MUTE, false), lp(M, W, 4));

        pulse = new PulseView(this);
        col.addView(pulse, lp(M, dp(290), 16));

        String info;
        if (vib == null || !vib.hasVibrator()) info = "⚠ 이 기기에는 진동 모터가 없어요";
        else if (ampCtl) info = "✓ 이 폰은 진동 세기 조절이 돼요 → HD 진동으로 재생";
        else info = "이 폰은 진동 켜기/끄기만 돼요 → 기본 진동으로 재생";
        motorInfo = text(info, 14, ampCtl ? 0xFF7CF0B0 : 0xFFFFD23F, false);
        col.addView(motorInfo, lp(M, W, 10));

        Button vset = button("📳 휴대폰 진동 세기 설정 열기 → '미디어'를 끝까지", PANEL, INK);
        vset.setTextSize(13);
        vset.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS)); }
            catch (Exception e) { try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception ignored) {} }
        });
        col.addView(vset, lp(M, W, 8));

        Button pick = button("＋ MP3 고르기", PANEL, INK);
        GradientDrawable pg = round(PANEL, 18);
        pg.setStroke(dp(2), SUP, dp(8), dp(6));
        pick.setBackground(pg);
        pick.setMinHeight(dp(58));
        pick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            try { startActivityForResult(i, REQ_PICK); } catch (Exception ignored) {}
        });
        col.addView(pick, lp(M, W, 14));
        fname = text("", 15, INK, true);
        fname.setGravity(Gravity.CENTER);
        col.addView(fname, lp(M, W, 8));

        // 조절판
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(PANEL, 22));
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        col.addView(panel, lp(M, W, 14));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        play = button("▶", ACC, 0xFFFFFFFF);
        play.setTextSize(24);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ACC);
        play.setBackground(circle);
        play.setEnabled(false);
        play.setAlpha(0.4f);
        play.setOnClickListener(v -> togglePlay());
        row.addView(play, new LinearLayout.LayoutParams(dp(64), dp(64)));

        LinearLayout sc = new LinearLayout(this);
        sc.setOrientation(LinearLayout.VERTICAL);
        seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(ACC));
        seek.setThumbTintList(ColorStateList.valueOf(ACC));
        seek.setEnabled(false);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) cur.setText(fmt(p)); }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (player != null) {
                    player.seekTo(s.getProgress());
                    if (player.isPlaying()) { h.removeCallbacks(vibLoop); h.postDelayed(vibLoop, 80); }
                }
            }
        });
        sc.addView(seek, new LinearLayout.LayoutParams(M, dp(36)));
        LinearLayout tr = new LinearLayout(this);
        cur = text("0:00", 13, MUTE, false);
        dur = text("0:00", 13, MUTE, false);
        dur.setGravity(Gravity.END);
        tr.addView(cur, new LinearLayout.LayoutParams(0, W, 1));
        tr.addView(dur, new LinearLayout.LayoutParams(0, W, 1));
        tr.setPadding(dp(14), 0, dp(14), 0);
        sc.addView(tr);
        LinearLayout.LayoutParams scl = new LinearLayout.LayoutParams(0, W, 1);
        scl.leftMargin = dp(8);
        row.addView(sc, scl);
        panel.addView(row);

        // 모드
        LinearLayout modes = new LinearLayout(this);
        modes.setBackground(round(BG, 16));
        modes.setPadding(dp(5), dp(5), dp(5), dp(5));
        String[] names = {"🎤 HD 노래", "🌊 강약", hgOk ? "📳 기기 변환" : "📳 기기 변환\n(미지원)"};
        for (int i = 0; i < 3; i++) {
            final int m = i;
            Button bt = button(names[i], BG, INK);
            bt.setTextSize(14);
            bt.setOnClickListener(v -> setMode(m));
            if (i == 2 && !hgOk) { bt.setEnabled(false); bt.setAlpha(0.4f); bt.setTextSize(12); }
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, W, 1);
            if (i > 0) l.leftMargin = dp(6);
            modes.addView(bt, l);
            modeBtn[i] = bt;
        }
        panel.addView(modes, lp(M, W, 14));

        // 감도
        LinearLayout sr = new LinearLayout(this);
        TextView st = text("진동 세기", 15, INK, true);
        sensLabel = text("", 14, MUTE, false);
        sensLabel.setGravity(Gravity.END);
        sr.addView(st, new LinearLayout.LayoutParams(0, W, 1));
        sr.addView(sensLabel, new LinearLayout.LayoutParams(0, W, 1));
        panel.addView(sr, lp(M, W, 16));
        SeekBar sb = new SeekBar(this);
        sb.setMax(9);
        sb.setProgress(sens - 1);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { sens = p + 1; updateSensLabel(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { save(); kickVib(); }
        });
        panel.addView(sb, new LinearLayout.LayoutParams(M, dp(40)));
        updateSensLabel();

        // 소리
        LinearLayout so = new LinearLayout(this);
        so.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout sot = new LinearLayout(this);
        sot.setOrientation(LinearLayout.VERTICAL);
        sot.addView(text("소리도 같이 듣기", 15, INK, true));
        sot.addView(text("끄면 진동으로만 노래가 나와요", 13, MUTE, false));
        so.addView(sot, new LinearLayout.LayoutParams(0, W, 1));
        soundSw = new Switch(this);
        soundSw.setChecked(sound);
        soundSw.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        soundSw.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACC, 0xFF4A3A66}));
        soundSw.setOnCheckedChangeListener((v, c) -> { sound = c; applyVolume(); save(); });
        so.addView(soundSw);
        panel.addView(so, lp(M, W, 14));

        TextView hint = text(
                "🎤 HD 노래: 모터를 계속 세게 돌리면서 멜로디 음높이대로 세기를 출렁여서 \"웅~\" 하고 노래를 불러요.\n"
                        + "🌊 강약: 음정 없이 노래 크기대로 제일 세고 부드럽게 진동해요.\n"
                        + "진동 세기를 끝까지(최대) 올리면 소리가 나는 동안 휴대폰이 낼 수 있는 최대 세기로 진동해요.\n"
                        + "📳 기기 변환: 안드로이드 12+ 일부 폰에 있는 '소리→진동' 기능을 그대로 써요. 소리를 켜야 잘 돼요.\n\n"
                        + "💡 휴대폰을 책상이나 빈 상자 위에 엎어 두면 조이콘처럼 소리가 훨씬 크게 울려요. 진동이 약하면 휴대폰 설정의 진동 세기(미디어/터치)를 올려 주세요.",
                13, MUTE, false);
        hint.setLineSpacing(0, 1.25f);
        col.addView(hint, lp(M, W, 16));

        setContentView(sv);
        refreshModeButtons();
    }

    void updateSensLabel() {
        sensLabel.setText(sens >= 10 ? "최대 💥" : sens <= 3 ? "약하게" : sens <= 7 ? "보통" : "강하게");
    }

    void refreshModeButtons() {
        for (int i = 0; i < 3; i++) {
            boolean on = i == mode;
            modeBtn[i].setBackground(round(on ? SUP : BG, 12));
            modeBtn[i].setTextColor(on ? 0xFFFFFFFF : INK);
        }
    }

    void setMode(int m) {
        if (m == Engine.DEVICE && !hgOk) return;
        mode = m;
        refreshModeButtons();
        applyHg();
        save();
        kickVib();
    }

    void kickVib() {
        if (player != null && player.isPlaying()) {
            h.removeCallbacks(vibLoop);
            if (mode == Engine.DEVICE && vib != null) vib.cancel();
            h.post(vibLoop);
        }
    }

    void save() {
        getSharedPreferences("vp", MODE_PRIVATE).edit()
                .putInt("sens3", sens).putInt("mode", mode).putBoolean("sound", sound).apply();
    }

    // ---------- 파일 ----------
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) load(data.getData());
    }

    String nameOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        String s = uri.getLastPathSegment();
        return s == null ? "노래" : s;
    }

    void load(final Uri uri) {
        if (loading) return;
        loading = true;
        pausePlay();
        releasePlayer();
        engine = null;
        play.setEnabled(false);
        play.setAlpha(0.4f);
        seek.setEnabled(false);
        final String name = nameOf(uri);
        fname.setText("🎵 " + name);
        pulse.label = "노래 읽는 중…";
        new Thread(() -> {
            try {
                float[] x = Decoder.decode(this, uri, f -> runOnUiThread(() ->
                        pulse.label = "노래 읽는 중 " + Math.round(f * 100) + "%"));
                Engine e = new Engine();
                e.analyze(x, f -> runOnUiThread(() ->
                        pulse.label = "멜로디 분석 중 " + Math.round(f * 100) + "%"));
                runOnUiThread(() -> {
                    loading = false;
                    engine = e;
                    if (preparePlayer(uri)) {
                        pulse.label = "▶ 를 눌러 재생하세요";
                        play.setEnabled(true);
                        play.setAlpha(1f);
                        seek.setEnabled(true);
                    } else pulse.label = "이 파일은 재생할 수 없어요";
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    loading = false;
                    fname.setText("");
                    pulse.label = "이 파일을 읽지 못했어요. 다른 MP3로 해 보세요";
                });
            }
        }).start();
    }

    boolean preparePlayer(Uri uri) {
        try {
            player = new MediaPlayer();
            AudioAttributes.Builder ab = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC);
            if (Build.VERSION.SDK_INT >= 29) ab.setHapticChannelsMuted(false);
            player.setAudioAttributes(ab.build());
            player.setDataSource(this, uri);
            player.prepare();
            applyVolume();
            player.setOnCompletionListener(mp -> {
                pausePlay();
                pulse.label = "끝! 다시 들으려면 ▶";
            });
            seek.setMax(player.getDuration());
            seek.setProgress(0);
            dur.setText(fmt(player.getDuration()));
            cur.setText("0:00");
            applyHg();
            return true;
        } catch (Exception e) {
            releasePlayer();
            return false;
        }
    }

    void applyVolume() {
        if (player != null) {
            float v = sound ? 1f : 0f;
            player.setVolume(v, v);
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

    // ---------- 재생 ----------
    void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) pausePlay();
        else {
            player.start();
            play.setText("❚❚");
            h.removeCallbacks(vibLoop);
            h.post(vibLoop);
        }
    }

    void pausePlay() {
        h.removeCallbacks(vibLoop);
        if (player != null && player.isPlaying()) player.pause();
        if (vib != null) vib.cancel();
        if (play != null) play.setText("▶");
    }

    void releasePlayer() {
        if (hg != null && Build.VERSION.SDK_INT >= 31) { Hg.release(hg); hg = null; }
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    long nowMs() {
        int cp = player.getCurrentPosition();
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

    void updateVisual() {
        if (player != null && player.isPlaying() && engine != null) {
            long t = nowMs();
            float v = engine.levelAt(t);
            for (int i = 0; i < pulse.bars.length; i++) pulse.bars[i] = engine.levelAt(t - i * 30L);
            float amp = Math.max(v > 0.04f ? (float) Math.sqrt(v) : 0, engine.beatAt(t, 120));
            if (mode == Engine.SONG) {
                float f0 = engine.pitchAt(t);
                if (f0 > 0 && v > 0.04f)
                    pulse.label = "♪ " + noteName(f0) + " · " + Math.round(Engine.fold(f0)) + "Hz로 웅~";
                else pulse.label = amp > 0.05f ? "부우웅~" : "…";
            } else if (mode == Engine.FLOW) {
                pulse.label = amp > 0.05f ? "부르르르… " + Math.round(amp * 100) + "%" : "…";
            } else {
                amp = v;
                pulse.label = "📳 기기가 소리를 진동으로 바꾸는 중";
            }
            pulse.amp = amp;
            // 박자 링
            float ts = t / 1000f;
            for (int i = Math.max(0, lastBeatIdx - 2); i < engine.beatT.length; i++) {
                if (engine.beatT[i] > ts) break;
                if (ts - engine.beatT[i] < 0.06f && i != lastBeatIdx) { lastBeatIdx = i; pulse.ring(); }
            }
            if (lastBeatIdx >= 0 && lastBeatIdx < engine.beatT.length && engine.beatT[lastBeatIdx] > ts + 1)
                lastBeatIdx = -1; // 뒤로 감기
            if (!userSeeking) seek.setProgress((int) t);
            cur.setText(fmt(t));
        } else {
            pulse.amp = 0;
            for (int i = 0; i < pulse.bars.length; i++) pulse.bars[i] *= 0.85f;
        }
        pulse.invalidate();
    }

    static String noteName(float f) {
        int m = (int) Math.round(12 * Math.log(f / 440.0) / Math.log(2)) + 69;
        return NOTE[((m % 12) + 12) % 12];
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ---------- 생명주기 ----------
    @Override
    protected void onStop() {
        super.onStop();
        pausePlay();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        if (vib != null) vib.cancel();
        releasePlayer();
    }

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
