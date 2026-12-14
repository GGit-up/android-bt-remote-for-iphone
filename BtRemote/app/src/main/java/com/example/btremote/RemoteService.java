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
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class RemoteService extends Service {

    public static final String ACTION_SCREEN_ON = "com.example.btremote.SCREEN_ON";
    public static final String PREFS = "remote_diag";
    private static final int NOTIF_ID = 1001;
    private static final String CHANNEL_ID = "remote_channel";

    private static String timeNow() {
        return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
    }

    private BroadcastReceiver screenOnReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            boolean isSystem = Intent.ACTION_SCREEN_ON.equals(action);
            int sysCount = sp.getInt("sysCount", 0);
            if (isSystem) sysCount++;

            String lastAction = isSystem ? "系统亮屏" : "App启动广播";
            String result;

            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i.putExtra("from_screen_on", true);
            try {
                context.startActivity(i);
                result = "拉起已调用";
            } catch (Exception e) {
                result = "拉起被拒:" + e.getMessage();
            }

            sp.edit()
                    .putInt("sysCount", sysCount)
                    .putString("lastTime", timeNow())
                    .putString("lastAction", lastAction)
                    .putString("lastResult", result)
                    .apply();

            refreshNotification();
        }
    };

    private void refreshNotification() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        int n = sp.getInt("sysCount", 0);
        String t = sp.getString("lastTime", "-");
        String act = sp.getString("lastAction", "-");
        String res = sp.getString("lastResult", "-");
        showNotification("亮屏" + n + "次 · " + t,
                act + " / " + res);
    }

    private void showNotification(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pFlag = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pFlag |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, pFlag);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Notification notif = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(ACTION_SCREEN_ON);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOnReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenOnReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        refreshNotification();
        return START_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "遥控器后台服务", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("保持遥控器在后台运行，亮屏后可立即操作");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(screenOnReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
