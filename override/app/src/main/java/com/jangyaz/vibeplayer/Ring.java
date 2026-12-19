package com.jangyaz.vibeplayer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** 노래를 전화 벨소리로 등록하고, 전화가 오면 그 노래에 맞춰 진동 */
public final class Ring {
    static final int LEN = 60000; // 처음 60초 분량 진동
    static Vibrator vib; // 같은 Vibrator로 켜고 꺼야 취소가 됨
    static long[] T;
    static int[] A;

    static Vibrator vibrator(Context c) {
        if (vib == null) {
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = c.getSystemService(VibratorManager.class);
                vib = vm != null ? vm.getDefaultVibrator() : null;
            } else vib = c.getSystemService(Vibrator.class);
        }
        return vib;
    }

    /** 백그라운드 스레드에서 부르기: 노래 복사 → 벨소리 지정 → 진동 파형 저장 */
    static void setup(Context c, Uri src, String name, Engine e, int sens, boolean ampCtl) throws Exception {
        if (Build.VERSION.SDK_INT < 29) throw new Exception("안드로이드 10 이상에서만 돼요");
        ContentResolver cr = c.getContentResolver();
        SharedPreferences sp = c.getSharedPreferences("vp", Context.MODE_PRIVATE);
        String old = sp.getString("ringUri", null);
        if (old != null) {
            try { cr.delete(Uri.parse(old), null, null); } catch (Exception ignored) {}
        }
        String mime = cr.getType(src);
        if (mime == null || !mime.startsWith("audio/")) mime = "audio/mpeg";
        String base = (name == null ? "노래" : name).replaceAll("[\\\\/:*?\"<>|]", "_");

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "진동플레이어_" + base);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_RINGTONES);
        cv.put(MediaStore.Audio.Media.IS_RINGTONE, 1);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri out = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
        if (out == null) throw new Exception("벨소리 파일을 만들지 못했어요");
        try (InputStream in = cr.openInputStream(src); OutputStream os = cr.openOutputStream(out)) {
            if (in == null || os == null) throw new Exception("노래 파일을 복사하지 못했어요");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        cv.clear();
        cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(out, cv, null, null);
        RingtoneManager.setActualDefaultRingtoneUri(c, RingtoneManager.TYPE_RINGTONE, out);

        Engine.Wave w = e.build(0, LEN, Engine.RING, sens, ampCtl);
        File f = new File(c.getFilesDir(), "ring.bin");
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            d.writeInt(w.t.length);
            for (int i = 0; i < w.t.length; i++) { d.writeLong(w.t[i]); d.writeInt(w.a[i]); }
        }
        T = w.t;
        A = w.a;
        sp.edit().putString("ringUri", out.toString()).putString("ringName", name).putBoolean("ringOn", true).apply();
    }

    static boolean load(Context c) {
        if (T != null) return true;
        File f = new File(c.getFilesDir(), "ring.bin");
        if (!f.exists()) return false;
        try (DataInputStream d = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int n = d.readInt();
            long[] t = new long[n];
            int[] a = new int[n];
            for (int i = 0; i < n; i++) { t[i] = d.readLong(); a[i] = d.readInt(); }
            T = t;
            A = a;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 노래의 posMs 지점부터 진동. 끝에 조용한 1초를 반복으로 붙여서
     * 휴대폰 기본 벨 진동(반복 진동)보다 우선하게 함. 전화를 받거나 끊으면 stop()으로 끔.
     */
    static void fire(Context c, long posMs) {
        Vibrator v = vibrator(c);
        if (v == null || T == null || T.length == 0) return;
        if (posMs < 0) posMs = 0;
        int i = 0;
        long acc = 0;
        while (i < T.length && acc + T[i] <= posMs) { acc += T[i]; i++; }
        int n = T.length - i;
        long[] t = new long[n + 1];
        int[] a = new int[n + 1];
        for (int k = 0; k < n; k++) { t[k] = T[i + k]; a[k] = A[i + k]; }
        if (n > 0) t[0] -= (posMs - acc);
        t[n] = 1000;
        a[n] = 0;
        if (n == 0) return;
        try {
            VibrationEffect e = VibrationEffect.createWaveform(t, a, n);
            if (Build.VERSION.SDK_INT >= 33)
                v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE));
            else
                v.vibrate(e, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
        } catch (Exception ignored) {}
    }

    static void stop(Context c) {
        Vibrator v = vibrator(c);
        if (v != null) v.cancel();
    }
}
