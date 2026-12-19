package com.jangyaz.vibeplayer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

/** 전화가 울리면 벨소리 노래에 맞춰 진동, 받거나 끊으면 멈춤 */
public class CallReceiver extends BroadcastReceiver {
    static final Handler H = new Handler(Looper.getMainLooper());
    static final Object TOKEN = new Object();
    static boolean ringing;
    static long t0;

    @Override
    public void onReceive(Context c, Intent i) {
        if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(i.getAction())) return;
        String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
        final Context ac = c.getApplicationContext();
        SharedPreferences sp = ac.getSharedPreferences("vp", Context.MODE_PRIVATE);

        if (TelephonyManager.EXTRA_STATE_RINGING.equals(st)) {
            if (Core.I != null && Core.I.isPlaying()) Core.I.pause(); // 듣던 노래는 멈춤
            if (ringing || !sp.getBoolean("ringOn", false)) return;
            if (!Ring.load(ac)) return;
            ringing = true;
            t0 = SystemClock.elapsedRealtime();
            final int offset = sp.getInt("ringOffset", 0); // +면 진동을 늦게, -면 빨리
            final PendingResult pr = goAsync();
            long first = Math.max(0, offset);
            long now = SystemClock.uptimeMillis();
            // 휴대폰 기본 진동이 늦게 시작해도 다시 덮어쓰도록 몇 번 더 보냄
            for (long extra : new long[]{0, 1500, 4000}) {
                H.postAtTime(() -> {
                    if (ringing) Ring.fire(ac, SystemClock.elapsedRealtime() - t0 - offset);
                }, TOKEN, now + first + extra);
            }
            // 안전장치: 혹시 끊김 신호를 못 받아도 진동이 남지 않게
            H.postAtTime(() -> { ringing = false; Ring.stop(ac); }, TOKEN, now + Ring.LEN + 15000);
            H.postDelayed(pr::finish, 6000);
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(st) || TelephonyManager.EXTRA_STATE_OFFHOOK.equals(st)) {
            if (ringing) {
                ringing = false;
                H.removeCallbacksAndMessages(TOKEN);
                Ring.stop(ac);
            }
        }
    }
}
