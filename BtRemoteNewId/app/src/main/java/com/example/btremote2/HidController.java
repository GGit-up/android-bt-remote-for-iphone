package com.example.btremote2;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

public final class HidController {

    public interface Listener {
        void onConnection(boolean connected, String name);
        void onRegistered(boolean registered);
        void onKey(String label);
    }

    private static final HidController I = new HidController();
    public static HidController get() { return I; }

    private BluetoothHidDevice hid;
    private BluetoothDevice device;
    private Context app;
    private Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private HidController() {}

    public void init(Context c) {
        if (app == null) app = c.getApplicationContext();
    }

    public void setListener(Listener l) { listener = l; }
    public void setHid(BluetoothHidDevice h) { hid = h; }
    public BluetoothHidDevice getHid() { return hid; }
    public void setDevice(BluetoothDevice d) { device = d; }
    public BluetoothDevice getDevice() { return device; }
    public boolean isConnected() { return device != null; }

    public boolean sendKey(int mask, String label) {
        vibrate();
        final String lbl = label;
        main.post(() -> { if (listener != null) listener.onKey(lbl); });
        if (hid == null || device == null) return false;
        try {
            byte[] press = new byte[]{(byte) mask};
            byte[] release = new byte[]{0x00};
            boolean ok = hid.sendReport(device, 1, press);
            if (ok) {
                main.postDelayed(() -> {
                    try { hid.sendReport(device, 1, release); } catch (Exception ignored) {}
                }, 60);
            }
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    public void disconnect() {
        if (hid != null && device != null) {
            try { hid.disconnect(device); } catch (Exception ignored) {}
        }
        device = null;
    }

    public void vibrate() {
        if (app == null) return;
        try {
            Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(35);
                }
            }
        } catch (Exception ignored) {}
    }
}
