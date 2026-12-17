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
import android.widget.RemoteViews;

public class RemoteService extends Service {

    public static final String ACTION_SCREEN_ON = "com.example.btremote.SCREEN_ON";
    public static final String ACTION_TRACK = "com.example.btremote.TRACK";
    public static final String ACTION_PLAYSTATE = "com.example.btremote.PLAYSTATE";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ARTIST = "artist";
    public static final String EXTRA_PLAYING = "playing";
    private static final int NOTIF_ID = 1001;
    private static final int NOTIF_ID_LEGACY = 1002; // 旧版全屏兜底通知，清掉残留
    private static final String CHANNEL_ID = "remote_channel_new";

    // 最近一次歌名/播放状态，静态保存，供通知刷新使用
    private static String sTitle = "";
    private static String sArtist = "";
    private static boolean sPlaying = false;   // true=播放中，false=暂停
    private static boolean sHasPlayState = false; // 是否已收到过播放状态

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

    // 注意：不再监听亮屏广播从后台拉起界面。
    // 该动作会让 ColorOS 重新激活唤醒状态，导致按电源键息屏被立刻顶回；
    // 而且 Activity 在前台时靠 setShowWhenLocked(true) 就能在锁屏上显示，无需拉起。

    // 歌名 + 播放状态更新
    private BroadcastReceiver trackReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String act = intent.getAction();
            if (ACTION_PLAYSTATE.equals(act)) {
                sPlaying = intent.getBooleanExtra(EXTRA_PLAYING, false);
                sHasPlayState = true;
                refreshForeground();
                return;
            }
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

        // 歌名 + 播放状态广播
        IntentFilter trackFilter = new IntentFilter();
        trackFilter.addAction(ACTION_TRACK);
        trackFilter.addAction(ACTION_PLAYSTATE);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(trackReceiver, trackFilter, Context.RECEIVER_NOT_EXPORTED);
            } else {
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

        // 折叠态系统按钮：下拉通知栏即可看到并直接操作，无需手动展开。
        // ColorOS 最多渲染 4 个（第 5 个音量+可能被吞），完整的 5 键在展开布局里。
        b.addAction(action(ctx, NotificationActionReceiver.KEY_PREV, "上一首",
                android.R.drawable.ic_media_previous, 1));
        // 播放按钮图标直接反映状态：播放中显示⏸(点它暂停)，暂停显示▶(点它播放)
        int playIcon = (!sHasPlayState || sPlaying)
                ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
        b.addAction(action(ctx, NotificationActionReceiver.KEY_PLAY,
                (sHasPlayState && !sPlaying) ? "播放" : "暂停", playIcon, 2));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_NEXT, "下一首",
                android.R.drawable.ic_media_next, 3));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_VOLDOWN, "音量−",
                R.drawable.ic_volume_down, 4));
        b.addAction(action(ctx, NotificationActionReceiver.KEY_VOLUP, "音量+",
                R.drawable.ic_volume_up, 5));

        // 展开布局：自定义 5 键（带按压态）+ 歌名/歌手，补齐系统按钮显示不全的部分。
        try {
            RemoteViews big = new RemoteViews(ctx.getPackageName(), R.layout.notification_remote);
            // 自定义布局里的歌名/歌手（系统 addAction 那套在 ColorOS 上不显示歌名）
            big.setTextViewText(R.id.notify_title, title);
            big.setTextViewText(R.id.notify_artist, sArtist.isEmpty() ? "下拉可直接遥控" : sArtist);
            // 展开态播放按钮文字同样反映当前状态（⏸=播放中，▶=暂停）
            big.setTextViewText(R.id.notify_play,
                    (!sHasPlayState || sPlaying) ? "⏸" : "▶");
            big.setOnClickPendingIntent(R.id.notify_prev, actionPi(ctx, NotificationActionReceiver.KEY_PREV, 11));
            big.setOnClickPendingIntent(R.id.notify_play, actionPi(ctx, NotificationActionReceiver.KEY_PLAY, 12));
            big.setOnClickPendingIntent(R.id.notify_next, actionPi(ctx, NotificationActionReceiver.KEY_NEXT, 13));
            big.setOnClickPendingIntent(R.id.notify_voldown, actionPi(ctx, NotificationActionReceiver.KEY_VOLDOWN, 14));
            big.setOnClickPendingIntent(R.id.notify_volup, actionPi(ctx, NotificationActionReceiver.KEY_VOLUP, 15));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                b.setStyle(new Notification.DecoratedCustomViewStyle());
            }
            b.setCustomBigContentView(big);
        } catch (Exception ignored) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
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

    /** 自定义 RemoteViews 按钮的点击 PendingIntent */
    private static PendingIntent actionPi(Context ctx, String key, int reqCode) {
        Intent i = new Intent(ctx, NotificationActionReceiver.class);
        i.putExtra(NotificationActionReceiver.EXTRA_KEY, key);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) f |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, reqCode, i, f);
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
