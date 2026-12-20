package com.jangyaz.vibeplayer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity implements Core.Listener {
    static final int REQ_PICK = 7, REQ_PHONE = 8, REQ_NOTI = 9;
    static final int BG = 0xFF150C24, PANEL = 0xFF221538, INK = 0xFFF4EEFF, MUTE = 0xFFA796C4,
            ACC = 0xFFFF3D7F, SUP = 0xFF7C4DFF;
    static final String[] NOTE = {"도", "도#", "레", "레#", "미", "파", "파#", "솔", "솔#", "라", "라#", "시"};

    Core core;
    int lastBeatIdx = -1;
    boolean userSeeking = false, pendingRing = false;

    PulseView pulse;
    TextView fname, cur, dur, sensLabel, motorInfo, ringStatus, offLabel;
    Button play, ringSet;
    SeekBar seek, offBar;
    Button[] modeBtn = new Button[4];
    Switch soundSw, ringSw, repeatSw;
    final Handler h = new Handler(Looper.getMainLooper());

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
        core = Core.get(this);
        core.listener = this;
        buildUi();
        onChanged();
        refreshRing();
        h.post(uiLoop);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);

        Intent it = getIntent();
        if (it != null && Intent.ACTION_VIEW.equals(it.getAction()) && it.getData() != null)
            core.load(it.getData(), nameOf(it.getData()));
    }

    @Override
    protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        if (it != null && it.getData() != null) core.load(it.getData(), nameOf(it.getData()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        core.listener = this;
        onChanged();
        refreshRing();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        if (core.listener == this) core.listener = null;
        // 재생은 멈추지 않음 → 백그라운드에서 계속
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

    LinearLayout panel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackground(round(PANEL, 22));
        p.setPadding(dp(16), dp(16), dp(16), dp(16));
        return p;
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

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
        if (core.vib == null || !core.vib.hasVibrator()) info = "⚠ 이 기기에는 진동 모터가 없어요";
        else if (core.ampCtl) info = "✓ 이 폰은 진동 세기 조절이 돼요 → HD 진동으로 재생";
        else info = "이 폰은 진동 켜기/끄기만 돼요 → 기본 진동으로 재생";
        motorInfo = text(info, 14, core.ampCtl ? 0xFF7CF0B0 : 0xFFFFD23F, false);
        col.addView(motorInfo, lp(M, W, 10));

        Button vset = button("📳 휴대폰 진동 세기 설정 열기 → '미디어'·'전화'를 끝까지", PANEL, INK);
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

        // ---------- 재생 조절판 ----------
        LinearLayout panel = panel();
        col.addView(panel, lp(M, W, 14));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        play = button("▶", ACC, 0xFFFFFFFF);
        play.setTextSize(24);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ACC);
        play.setBackground(circle);
        play.setOnClickListener(v -> core.toggle());
        row.addView(play, new LinearLayout.LayoutParams(dp(64), dp(64)));

        LinearLayout sc = new LinearLayout(this);
        sc.setOrientation(LinearLayout.VERTICAL);
        seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(ACC));
        seek.setThumbTintList(ColorStateList.valueOf(ACC));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) cur.setText(fmt(p)); }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { userSeeking = false; core.seek(s.getProgress()); }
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

        // 모드 (2줄 × 2칸)
        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.VERTICAL);
        modes.setBackground(round(BG, 16));
        modes.setPadding(dp(5), dp(5), dp(5), dp(5));
        String[] names = {"🎤 HD 노래", "🌊 강약",
                core.hgOk ? "📳 기기 변환" : "📳 기기 변환\n(미지원)",
                core.hgOk ? "🗣 보컬 변환" : "🗣 보컬 변환\n(미지원)"};
        LinearLayout mrow = null;
        for (int i = 0; i < 4; i++) {
            final int m = i == 3 ? Engine.VOCAL : i;
            if (i % 2 == 0) {
                mrow = new LinearLayout(this);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(M, W);
                if (i > 0) rl.topMargin = dp(6);
                modes.addView(mrow, rl);
            }
            Button bt = button(names[i], BG, INK);
            bt.setTextSize(14);
            bt.setOnClickListener(v -> core.setMode(m));
            if (i >= 2 && !core.hgOk) { bt.setEnabled(false); bt.setAlpha(0.4f); bt.setTextSize(12); }
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, W, 1);
            if (i % 2 == 1) l.leftMargin = dp(6);
            mrow.addView(bt, l);
            modeBtn[i] = bt;
        }
        panel.addView(modes, lp(M, W, 14));

        // 진동 세기
        LinearLayout sr = new LinearLayout(this);
        TextView st = text("진동 세기", 15, INK, true);
        sensLabel = text("", 14, MUTE, false);
        sensLabel.setGravity(Gravity.END);
        sr.addView(st, new LinearLayout.LayoutParams(0, W, 1));
        sr.addView(sensLabel, new LinearLayout.LayoutParams(0, W, 1));
        panel.addView(sr, lp(M, W, 16));
        SeekBar sb = new SeekBar(this);
        sb.setMax(9);
        sb.setProgress(core.sens - 1);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { core.sens = p + 1; updateSensLabel(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { core.setSens(s.getProgress() + 1); }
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
        soundSw.setChecked(core.sound);
        tint(soundSw);
        soundSw.setOnCheckedChangeListener((v, c) -> core.setSound(c));
        so.addView(soundSw);
        panel.addView(so, lp(M, W, 14));

        // 반복 재생
        LinearLayout rpt = new LinearLayout(this);
        rpt.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout rptT = new LinearLayout(this);
        rptT.setOrientation(LinearLayout.VERTICAL);
        rptT.addView(text("🔁 반복 재생", 15, INK, true));
        rptT.addView(text("노래가 끝나면 처음부터 다시 틀어요", 13, MUTE, false));
        rpt.addView(rptT, new LinearLayout.LayoutParams(0, W, 1));
        repeatSw = new Switch(this);
        repeatSw.setChecked(core.repeat);
        tint(repeatSw);
        repeatSw.setOnCheckedChangeListener((v, c) -> core.setRepeat(c));
        rpt.addView(repeatSw);
        panel.addView(rpt, lp(M, W, 14));

        panel.addView(text("🔒 앱을 나가거나 화면을 꺼도 계속 재생돼요. 알림에서 일시정지·끄기를 할 수 있어요.", 13, MUTE, false), lp(M, W, 12));

        // ---------- 벨소리 진동 ----------
        LinearLayout rp = panel();
        col.addView(rp, lp(M, W, 14));
        rp.addView(text("📞 전화 벨소리 진동", 18, INK, true));
        rp.addView(text("지금 고른 노래를 전화 벨소리로 정하고, 전화가 오면 그 노래 박자에 맞춰 진동해요.", 13, MUTE, false), lp(M, W, 4));
        ringSet = button("이 노래를 벨소리로 + 진동 맞추기", SUP, 0xFFFFFFFF);
        ringSet.setOnClickListener(v -> startRingSetup());
        rp.addView(ringSet, lp(M, W, 12));
        ringStatus = text("", 14, INK, false);
        rp.addView(ringStatus, lp(M, W, 10));

        LinearLayout rr = new LinearLayout(this);
        rr.setGravity(Gravity.CENTER_VERTICAL);
        rr.addView(text("전화 올 때 노래 진동", 15, INK, true), new LinearLayout.LayoutParams(0, W, 1));
        ringSw = new Switch(this);
        tint(ringSw);
        ringSw.setOnCheckedChangeListener((v, c) -> {
            core.prefs().edit().putBoolean("ringOn", c).apply();
            if (c && core.prefs().getString("ringName", null) == null) toast("먼저 '이 노래를 벨소리로'를 눌러 주세요");
        });
        rr.addView(ringSw);
        rp.addView(rr, lp(M, W, 10));

        LinearLayout orow = new LinearLayout(this);
        orow.addView(text("진동 타이밍", 15, INK, true), new LinearLayout.LayoutParams(0, W, 1));
        offLabel = text("", 14, MUTE, false);
        offLabel.setGravity(Gravity.END);
        orow.addView(offLabel, new LinearLayout.LayoutParams(0, W, 1));
        rp.addView(orow, lp(M, W, 12));
        offBar = new SeekBar(this);
        offBar.setMax(20);
        offBar.setProgressTintList(ColorStateList.valueOf(ACC));
        offBar.setThumbTintList(ColorStateList.valueOf(ACC));
        offBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                int off = (p - 10) * 100;
                offLabel.setText(offText(off));
                if (u) core.prefs().edit().putInt("ringOffset", off).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        rp.addView(offBar, new LinearLayout.LayoutParams(M, dp(40)));

        TextView rh = text(
                "💡 벨소리가 진동보다 늦게 들리면 타이밍을 + 쪽으로, 빠르면 - 쪽으로 옮겨 주세요.\n"
                        + "💡 전화 진동 세기는 휴대폰 설정 → 소리 및 진동 → 진동 세기 → '전화'에서 올려 주세요. 무음 모드에서는 진동하지 않아요.\n"
                        + "💡 휴대폰 설정 → 애플리케이션 → 진동 플레이어 → 배터리 → '제한 없음'으로 해 두면 전화 올 때 더 확실하게 작동해요.",
                13, MUTE, false);
        rh.setLineSpacing(0, 1.25f);
        rp.addView(rh, lp(M, W, 8));

        TextView hint = text(
                "🎤 HD 노래: 모터를 계속 세게 돌리면서 멜로디 음높이대로 세기를 출렁여서 \"웅~\" 하고 노래를 불러요.\n"
                        + "🌊 강약: 음정 없이 노래 크기대로 제일 세고 부드럽게 진동해요.\n"
                        + "진동 세기를 끝까지(최대) 올리면 소리가 나는 동안 휴대폰이 낼 수 있는 최대 세기로 진동해요.\n"
                        + "📳 기기 변환: 안드로이드 12+ 일부 폰에 있는 '소리→진동' 기능을 그대로 써요. 소리를 켜야 잘 돼요.\n"
                        + "🗣 보컬 변환: 노래에서 목소리만 뽑아서 기기 변환에 넣어요. 드럼·베이스가 빠져서 노래 부르는 소리가 진동으로 또렷해요. 처음 한 번은 보컬을 뽑느라 10~30초쯤 걸려요(다음부턴 바로). 소리를 켜면 보컬이 조금 더 크게 섞여 들려요.\n\n"
                        + "💡 휴대폰을 책상이나 빈 상자 위에 엎어 두면 조이콘처럼 소리가 훨씬 크게 울려요.",
                13, MUTE, false);
        hint.setLineSpacing(0, 1.25f);
        col.addView(hint, lp(M, W, 16));

        setContentView(sv);
    }

    void tint(Switch s) {
        s.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        s.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACC, 0xFF4A3A66}));
    }

    static String offText(int off) {
        if (off == 0) return "딱 맞춤 (0초)";
        return String.format(Locale.US, "%s%.1f초 %s", off > 0 ? "+" : "-", Math.abs(off) / 1000f, off > 0 ? "늦게" : "빨리");
    }

    void updateSensLabel() {
        int s = core.sens;
        sensLabel.setText(s >= 10 ? "최대 💥" : s <= 3 ? "약하게" : s <= 7 ? "보통" : "강하게");
    }

    void refreshModeButtons() {
        for (int i = 0; i < 4; i++) {
            boolean on = (i == 3 ? Engine.VOCAL : i) == core.mode;
            modeBtn[i].setBackground(round(on ? SUP : BG, 12));
            modeBtn[i].setTextColor(on ? 0xFFFFFFFF : INK);
        }
    }

    @Override
    public void onChanged() {
        boolean ready = core.player != null && !core.loading;
        play.setEnabled(ready);
        play.setAlpha(ready ? 1f : 0.4f);
        play.setText(core.isPlaying() ? "❚❚" : "▶");
        seek.setEnabled(ready);
        if (ready) {
            int d = core.duration();
            seek.setMax(d);
            dur.setText(fmt(d));
        }
        fname.setText(core.name != null ? "🎵 " + core.name : "");
        if (!core.isPlaying())
            pulse.label = core.mode == Engine.VOCAL && !core.vocalMsg.isEmpty() && !core.loading ? core.vocalMsg : core.label;
        refreshModeButtons();
        boolean canRing = core.engine != null && core.uri != null && !core.loading;
        ringSet.setEnabled(canRing);
        ringSet.setAlpha(canRing ? 1f : 0.4f);
    }

    void refreshRing() {
        SharedPreferences sp = core.prefs();
        String rn = sp.getString("ringName", null);
        ringStatus.setText(rn == null ? "지금 벨소리: 아직 없음" : "지금 벨소리: 🎵 " + rn);
        ringSw.setChecked(sp.getBoolean("ringOn", false));
        int off = sp.getInt("ringOffset", 0);
        offBar.setProgress(Math.max(0, Math.min(20, off / 100 + 10)));
        offLabel.setText(offText(off));
    }

    // ---------- 벨소리 설정 ----------
    void startRingSetup() {
        if (core.engine == null || core.uri == null) { toast("먼저 MP3를 골라 주세요"); return; }
        if (Build.VERSION.SDK_INT < 29) { toast("안드로이드 10 이상에서만 돼요"); return; }
        if (!Settings.System.canWrite(this)) {
            toast("'시스템 설정 변경'을 허용한 뒤, 돌아와서 다시 눌러 주세요");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {}
            return;
        }
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            pendingRing = true;
            requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, REQ_PHONE);
            return;
        }
        doRingSetup();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_PHONE && pendingRing) {
            pendingRing = false;
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) doRingSetup();
            else toast("'전화' 권한이 있어야 전화 올 때 진동할 수 있어요");
        }
    }

    void doRingSetup() {
        ringSet.setEnabled(false);
        ringStatus.setText("벨소리 만드는 중…");
        final Engine e = core.engine;
        final Uri u = core.uri;
        final String nm = core.name;
        final int s = core.sens;
        final boolean amp = core.ampCtl;
        new Thread(() -> {
            try {
                Ring.setup(getApplicationContext(), u, nm, e, s, amp);
                runOnUiThread(() -> {
                    onChanged();
                    refreshRing();
                    toast("벨소리로 설정했어요! 전화가 오면 노래에 맞춰 진동해요 📞");
                });
            } catch (Exception ex) {
                final String msg = ex.getMessage();
                runOnUiThread(() -> {
                    onChanged();
                    refreshRing();
                    toast("벨소리 설정 실패: " + msg);
                });
            }
        }).start();
    }

    // ---------- 파일 ----------
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            core.load(u, nameOf(u));
        }
    }

    String nameOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        String s = uri.getLastPathSegment();
        return s == null ? "노래" : s;
    }

    // ---------- 그림 ----------
    void updateVisual() {
        Engine engine = core.engine;
        if (core.isPlaying() && engine != null) {
            long t = core.nowMs();
            float v = engine.levelAt(t);
            for (int i = 0; i < pulse.bars.length; i++) pulse.bars[i] = engine.levelAt(t - i * 30L);
            float amp = Math.max(v > 0.04f ? (float) Math.sqrt(v) : 0, engine.beatAt(t, 120));
            if (core.mode == Engine.SONG) {
                float f0 = engine.pitchAt(t);
                if (f0 > 0 && v > 0.04f)
                    pulse.label = "♪ " + noteName(f0) + " · " + Math.round(Engine.fold(f0)) + "Hz로 웅~";
                else pulse.label = amp > 0.05f ? "부우웅~" : "…";
            } else if (core.mode == Engine.FLOW) {
                pulse.label = amp > 0.05f ? "부르르르… " + Math.round(amp * 100) + "%" : "…";
            } else if (core.mode == Engine.VOCAL) {
                amp = v;
                pulse.label = core.vplayer != null ? "🗣 보컬을 진동으로 바꾸는 중"
                        : core.vocalMsg.isEmpty() ? "🗣 보컬 준비 중…" : core.vocalMsg;
            } else {
                amp = v;
                pulse.label = "📳 기기가 소리를 진동으로 바꾸는 중";
            }
            pulse.amp = amp;
            float ts = t / 1000f;
            for (int i = Math.max(0, lastBeatIdx - 2); i < engine.beatT.length; i++) {
                if (engine.beatT[i] > ts) break;
                if (ts - engine.beatT[i] < 0.06f && i != lastBeatIdx) { lastBeatIdx = i; pulse.ring(); }
            }
            if (lastBeatIdx >= 0 && lastBeatIdx < engine.beatT.length && engine.beatT[lastBeatIdx] > ts + 1)
                lastBeatIdx = -1; // 뒤로 감기
            if (!userSeeking) seek.setProgress((int) t);
            cur.setText(fmt(t));
            if (!"❚❚".contentEquals(play.getText())) play.setText("❚❚");
        } else {
            pulse.amp = 0;
            for (int i = 0; i < pulse.bars.length; i++) pulse.bars[i] *= 0.85f;
            if (core.player != null && !"▶".contentEquals(play.getText())) play.setText("▶");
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
}
