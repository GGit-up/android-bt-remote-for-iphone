package com.example.btremote2;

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

    public static final String ACTION_SCREEN_ON = "com.example.btremote2.SCREEN_ON";
    public static final String ACTION_TRACK = "com.example.btremote2.TRACK";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ARTIST = "artist";
    private static final int NOTIF_ID = 1001;
    private static final int NOTIF_ID_LEGACY = 1002; // 旧版全屏兜底通知，清掉残留
    private static final String CHANNEL_ID = "remote_channel_new";

    // 最近一次歌名，静态保存，供通知刷新使用
    private static String sTitle = "";
    private static String sArtist = "";

    /** 由 MainActivity 收到 AMS 歌名时调用 */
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

    // 亮屏：无条件拉起界面（与第一版一致）。从后台 startActivity 时 ColorOS 会弹
    // "后台弹出界面"授权窗，用户同意后加入白名单，之后亮屏即可在锁屏显示。
    private BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("from_screen_on", true);
            try { context.startActivity(i); } catch (Exception ignored) {}
        }
    };

    // 歌名更新：只处理 ACTION_TRACK，独立 filter，避免被亮屏广播误触发
    private BroadcastReceiver trackReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String t = intent.getStringExtra(EXTRA_TITLE);
            String a = intent.getStringExtra(EXTRA_ARTIST);
            sTitle = t == null ? "" : t;
            sArtist = a == null ? "" : a;
            refreshForeground();
        }
    };

    private void refreshForeground() {
        try {
            Notification notif = buildNotification(this);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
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

        // 清掉旧版全屏兜底留下的残留通知
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID_LEGACY);
        } catch (Exception ignored) {}

        // 亮屏广播单独一个 filter
        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(ACTION_SCREEN_ON);
        // 歌名广播单独一个 filter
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
            sTitle = getStr(intent, EXTRA_TITLE);
            sArtist = getStr(intent, EXTRA_ARTIST);
        }
        startAsForeground();
        return START_STICKY;
    }

    private String getStr(Intent i, String key) {
        String v = i.getStringExtra(key);
        return v == null ? "" : v;
    }

    private void startAsForeground() {
        Notification notif = buildNotification(this);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception ignored) {
        }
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
                .setOngoing(true);

        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) f |= PendingIntent.FLAG_IMMUTABLE;
        b.setContentIntent(PendingIntent.getActivity(ctx, 0, open, f));

        // 五个遥控按钮：上一首 / 播放暂停 / 下一首 / 音量- / 音量+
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

        // MediaStyle：下拉与锁屏都能稳定显示媒体控制按钮；折叠态显示 上一首/播放/下一首
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Notification.MediaStyle style = new Notification.MediaStyle();
            style.setShowActionsInCompactView(0, 1, 2);
            b.setStyle(style);
            b.setCategory(Notification.CATEGORY_SERVICE);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            b.setShowWhen(false);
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
                    CHANNEL_ID, "遥控器后台服务", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("保持遥控器后台运行，下拉通知栏可直接遥控并显示歌名");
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
