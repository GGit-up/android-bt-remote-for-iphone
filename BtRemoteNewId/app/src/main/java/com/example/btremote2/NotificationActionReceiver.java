package com.example.btremote2;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

public class NotificationActionReceiver extends BroadcastReceiver {

    public static final String EXTRA_KEY = "key";
    public static final String KEY_NEXT = "next";
    public static final String KEY_PREV = "prev";
    public static final String KEY_PLAY = "play";
    public static final String KEY_VOLUP = "volup";
    public static final String KEY_VOLDOWN = "voldown";

    @Override
    public void onReceive(Context context, Intent intent) {
        HidController.get().init(context);
        String key = intent.getStringExtra(EXTRA_KEY);
        if (key == null) return;

        int mask;
        String label;
        switch (key) {
            case KEY_NEXT: mask = 0x01; label = "下一首"; break;
            case KEY_PREV: mask = 0x02; label = "上一首"; break;
            case KEY_PLAY: mask = 0x04; label = "播放/暂停"; break;
            case KEY_VOLUP: mask = 0x08; label = "音量加"; break;
            case KEY_VOLDOWN: mask = 0x10; label = "音量减"; break;
            default: return;
        }

        if (!HidController.get().isConnected()) {
            HidController.get().vibrate();
            Toast.makeText(context, "遥控器未连接 iPhone", Toast.LENGTH_SHORT).show();
            return;
        }
        HidController.get().sendKey(mask, label);
    }
}
