package com.jangyaz.vibeplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

/** 앱을 나가거나 화면을 꺼도 계속 재생·진동하게 해 주는 서비스 (알림에 일시정지/끄기 버튼) */
public class PlayService extends Service {
    static final int ID = 7;
    static final String CH = "play", A_TOGGLE = "toggle", A_STOP = "stop";
    static boolean running;

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Core c = Core.get(this);
        String a = intent != null ? intent.getAction() : null;
        startFg();
        if (A_TOGGLE.equals(a)) {
            c.toggle();
        } else if (A_STOP.equals(a)) {
            c.pause();
            running = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    void startFg() {
        running = true;
        Notification n = build(this);
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(ID, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    static void refresh(Context ctx) {
        if (!running) return;
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(ID, build(ctx));
        } catch (Exception ignored) {}
    }

    static Notification build(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "진동 재생", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.enableVibration(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        Core c = Core.get(ctx);
        boolean playing = c.isPlaying();
        int fl = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), fl);
        PendingIntent tog = PendingIntent.getService(ctx, 1,
                new Intent(ctx, PlayService.class).setAction(A_TOGGLE), fl);
        PendingIntent stop = PendingIntent.getService(ctx, 2,
                new Intent(ctx, PlayService.class).setAction(A_STOP), fl);
        Icon ic = Icon.createWithResource(ctx, R.drawable.ic_stat);
        return new Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(c.name != null ? c.name : "진동 플레이어")
                .setContentText(playing ? "진동으로 재생 중 📳" : "일시정지됨")
                .setContentIntent(open)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(ic, playing ? "일시정지" : "재생", tog).build())
                .addAction(new Notification.Action.Builder(ic, "끄기", stop).build())
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1))
                .build();
    }
}
