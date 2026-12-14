package com.example.btremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

public class RemoteService extends Service {

    public static final String ACTION_SCREEN_ON = "com.example.btremote.SCREEN_ON";
    public static final String ACTION_TRACK = "com.example.btremote.TRACK";
    public static final String ACTION_REFRESH = "com.example.btremote.REFRESH";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ARTIST = "artist";

    private static final int NOTIF_ID = 1001;
    private static final int NOTIF_ID_LEGACY = 1002;
    // 全新渠道：避开旧渠道在 ColorOS 上被降级/关闭的状态
    private static final String CHANNEL_ID = "remote_channel_v3";

    private static String sTitle = "";
    private static String sArtist = "";

    /** 界面上点“刷新通知栏”时调用，强制重建常驻通知 */
    public static void refresh(Context ctx) {
        Intent i = new Intent(ctx, RemoteService.class);
        i.setAction(ACTION_REFRESH);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception ignored) {
        }
    }

    /** 收到 AMS 歌名时调用 */
    public static void updateTrack(Context ctx, String title, String artist) {
        sTitle = title == null ? "" : title;
        sArtist = artist == null ? "" : artist;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildNotification(ctx));
            } catch (Exception ignored) {
            }
        }
    }

    // 亮屏拉起界面：系统授权后可在锁屏显示，保持与第一版一致
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("from_screen_on", true);
            try {
                context.startActivity(i);
            } catch (Exception ignored) {
            }
        }
    };

    private final BroadcastReceiver trackReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            sTitle = str(intent.getStringExtra(EXTRA_TITLE));
            sArtist = str(intent.getStringExtra(EXTRA_ARTIST));
            refreshForeground();
        }
    };

    private static String str(String s) {
        return s == null ? "" : s;
    }

    private void refreshForeground() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, buildNotification(this),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, buildNotification(this));
            }
        } catch (Exception ignored) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(this));
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        HidController.get().init(this);
        createChannel();
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIF_ID_LEGACY);
                nm.cancel(NOTIF_ID);
            }
        } catch (Exception ignored) {
        }

        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(ACTION_SCREEN_ON);
        IntentFilter trackFilter = new IntentFilter();
        trackFilter.addAction(ACTION_TRACK);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
                registerReceiver(trackReceiver, trackFilter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, screenFilter);
                registerReceiver(trackReceiver, trackFilter);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_TRACK.equals(intent.getAction())) {
            sTitle = str(intent.getStringExtra(EXTRA_TITLE));
            sArtist = str(intent.getStringExtra(EXTRA_ARTIST));
        }
        refreshForeground();
        return START_STICKY;
    }

    private static Notification buildNotification(Context ctx) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(ctx, CHANNEL_ID);
        } else {
            b = new Notification.Builder(ctx);
        }

        String title = sTitle.isEmpty() ? "蓝牙遥控器" : sTitle;
        String text = sArtist.isEmpty() ? "下拉可直接遥控 · 点击返回界面" : sArtist;

        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false);

        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) f |= PendingIntent.FLAG_IMMUTABLE;
        b.setContentIntent(PendingIntent.getActivity(ctx, 0, open, f));

        // 五个遥控按钮，普通通知样式，不用 MediaStyle
        b.addAction(action(ctx, NotificationActionReceiver.KEY_PREV, "上一首",
                android.R.drawable.ic_media_previous, 1));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_PLAY, "播放/暂停",
                android.R.drawable.ic_media_pause, 2));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_NEXT, "下一首",
                android.R.drawable.ic_media_next, 3));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_VOLDOWN, "音量−",
                android.R.drawable.ic_media_previous, 4));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_VOLUP, "音量+",
                android.R.drawable.ic_media_next, 5));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            b.setCategory(Notification.CATEGORY_SERVICE);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return b.build();
    }

    private static Notification.Action action(Context ctx, String key, String label, int icon, int reqCode) {
        Intent i = new Intent(ctx, NotificationActionReceiver.class);
        i.putExtra(NotificationActionReceiver.EXTRA_KEY, key);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) f |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, reqCode, i, f);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            return new Notification.Action.Builder(icon, label, pi).build();
        }
        return new Notification.Action(icon, label, pi);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "遥控器通知栏控制", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("下拉通知栏直接遥控播放并显示歌名");
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(screenReceiver);
            unregisterReceiver(trackReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
