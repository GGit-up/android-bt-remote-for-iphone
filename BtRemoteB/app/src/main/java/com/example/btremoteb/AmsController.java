package com.example.btremoteb;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AmsController {

    public interface Listener {
        void onStatus(String status);
        void onTrack(String artist, String album, String title);
        void onPlayback(int state);
        void onDevicesFound(List<BluetoothDevice> devices);
    }

    private static final String TAG = "AmsCtl";

    private static final UUID AMS_SERVICE = UUID.fromString("89D3502B-0F36-433A-8EF4-C502AD55F8DC");
    private static final UUID CHAR_REMOTE_CMD = UUID.fromString("9B3C81D8-57B1-4A8A-B8DF-0E56F7CA51C2");
    private static final UUID CHAR_ENTITY_UPDATE = UUID.fromString("2F7CABCE-808D-411F-9A0C-BB92BA96C102");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");

    public static final byte CMD_PLAY = 0x02;
    public static final byte CMD_PAUSE = 0x01;
    public static final byte CMD_NEXT = 0x03;
    public static final byte CMD_PREV = 0x04;
    public static final byte CMD_VOLUP = 0x05;
    public static final byte CMD_VOLDOWN = 0x06;

    private Context ctx;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rcChar;
    private BluetoothGattCharacteristic euChar;
    private boolean scanning = false;
    private Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice dev = result.getDevice();
            if (dev == null) return;
            String name = dev.getName();
            if (name == null || name.isEmpty()) return;
            found.put(dev.getAddress(), dev);
            main.post(() -> {
                if (listener != null) listener.onDevicesFound(new ArrayList<>(found.values()));
            });
        }

        @Override
        public void onScanFailed(int errorCode) {
            status("扫描失败，错误码 " + errorCode);
            scanning = false;
        }
    };

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                main.post(() -> {
                    status("GATT 连接失败（错误 " + status + "）。已配对设备若仅支持经典蓝牙，AMS 无法连接。");
                    AmsController.this.gatt = null;
                });
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                status("已连接，正在发现 AMS 媒体服务…");
                main.postDelayed(() -> {
                    try { g.discoverServices(); } catch (Exception e) { status("服务发现异常"); }
                }, 300);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                status("已断开");
                AmsController.this.gatt = null;
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("服务发现失败（" + status + "）");
                return;
            }
            List<BluetoothGattService> services = g.getServices();
            StringBuilder sb = new StringBuilder();
            if (services != null) {
                for (BluetoothGattService s : services) {
                    sb.append(s.getUuid().toString().substring(0, Math.min(8, s.getUuid().toString().length())))
                      .append(" ");
                }
            }
            Log.d(TAG, "services: " + sb);

            BluetoothGattService svc = g.getService(AMS_SERVICE);
            if (svc == null) {
                status("未找到 AMS 服务。设备服务: " + sb + " —— 该连接未暴露媒体服务");
                return;
            }
            rcChar = svc.getCharacteristic(CHAR_REMOTE_CMD);
            euChar = svc.getCharacteristic(CHAR_ENTITY_UPDATE);
            if (rcChar == null || euChar == null) {
                status("AMS 特征值缺失");
                return;
            }
            status("AMS 服务就绪，订阅媒体信息…");
            enableNotify(g, euChar);
            main.postDelayed(() -> enableNotify(g, rcChar), 250);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (c.getUuid().equals(CHAR_ENTITY_UPDATE)) {
                parseEntityUpdate(c.getValue());
            } else if (c.getUuid().equals(CHAR_REMOTE_CMD)) {
                byte[] v = c.getValue();
                StringBuilder sb = new StringBuilder();
                if (v != null) for (byte b : v) sb.append(String.format("%02X ", b));
                Log.d(TAG, "remote cmd support: " + sb);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (c != null && c.getUuid().equals(CHAR_REMOTE_CMD)) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    status("命令写入失败（" + status + "）");
                } else {
                    Log.d(TAG, "remote cmd write ok");
                }
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("订阅失败（" + status + "）");
                return;
            }
            if (d.getUuid().equals(CCCD)) {
                BluetoothGattCharacteristic parent = d.getCharacteristic();
                if (parent != null && parent.getUuid().equals(CHAR_ENTITY_UPDATE)) {
                    status("订阅成功，等待媒体信息");
                    subscribe();
                } else if (parent != null && parent.getUuid().equals(CHAR_REMOTE_CMD)) {
                    Log.d(TAG, "remote cmd notify subscribed");
                }
            }
        }
    };

    public AmsController(Context ctx) {
        this.ctx = ctx;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        if (adapter != null) scanner = adapter.getBluetoothLeScanner();
    }

    public void setListener(Listener l) { listener = l; }

    private void status(String s) {
        final String msg = s;
        Log.d(TAG, msg);
        main.post(() -> { if (listener != null) listener.onStatus(msg); });
    }

    public List<BluetoothDevice> getBondedDevices() {
        List<BluetoothDevice> out = new ArrayList<>();
        if (adapter == null) return out;
        try {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                if (d.getName() != null && !d.getName().isEmpty()) out.add(d);
            }
        } catch (SecurityException e) {
            status("读取已配对设备被拒绝");
        }
        return out;
    }

    public void startScan() {
        if (adapter == null || !adapter.isEnabled()) {
            status("请先开启蓝牙");
            return;
        }
        if (scanner == null) {
            status("本机不支持 BLE 扫描");
            return;
        }
        found.clear();
        stopScan();
        status("扫描中…（下方列出所有发现的设备）");
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        try {
            scanner.startScan(null, settings, scanCb);
            scanning = true;
            main.postDelayed(() -> {
                if (scanning) stopScan();
                status("扫描完成，共发现 " + found.size() + " 个设备");
            }, 8000);
        } catch (SecurityException e) {
            status("扫描权限被拒绝");
        }
    }

    public void stopScan() {
        if (scanner != null && scanning) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
            scanning = false;
        }
    }

    public void connect(BluetoothDevice dev) {
        if (dev == null) return;
        stopScan();
        status("正在连接 " + dev.getName() + " …");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                gatt = dev.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = dev.connectGatt(ctx, false, gattCb);
            }
        } catch (SecurityException e) {
            status("连接权限被拒绝");
        }
    }

    private void enableNotify(BluetoothGatt g, BluetoothGattCharacteristic c) {
        try {
            g.setCharacteristicNotification(c, true);
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d != null) {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            } else {
                status("CCCD 描述符缺失");
            }
        } catch (Exception e) {
            status("开启通知失败：" + e.getMessage());
        }
    }

    private void subscribe() {
        if (euChar == null || gatt == null) return;
        try {
            euChar.setValue(new byte[]{0x00, 0x00, 0x00, 0x01, 0x02});
            gatt.writeCharacteristic(euChar);
            main.postDelayed(() -> {
                if (euChar != null && gatt != null) {
                    try {
                        euChar.setValue(new byte[]{0x02, 0x00, 0x00, 0x01, 0x02, 0x03});
                        gatt.writeCharacteristic(euChar);
                    } catch (Exception ignored) {}
                }
            }, 200);
        } catch (Exception e) {
            status("订阅失败：" + e.getMessage());
        }
    }

    public void sendCommand(byte cmd) {
        if (rcChar == null || gatt == null) {
            status("未连接，无法发送");
            return;
        }
        try {
            rcChar.setValue(new byte[]{cmd});
            rcChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            gatt.writeCharacteristic(rcChar);
        } catch (Exception e) {
            status("发送失败：" + e.getMessage());
        }
    }

    private String curArtist = "", curAlbum = "", curTitle = "";

    private void parseEntityUpdate(byte[] data) {
        if (data == null || data.length < 4) return;
        int entity = data[0] & 0xFF;
        int attrId = data[1] & 0xFF;
        int flags = data[2] & 0xFF;
        String value = new String(data, 3, data.length - 3, java.nio.charset.StandardCharsets.UTF_8);
        final String val = value.trim();
        Log.d(TAG, "notify entity=" + entity + " attr=" + attrId + " flags=" + flags + " val=" + val);

        main.post(() -> {
            if (listener == null) return;
            if (entity == 0x00 && attrId == 1) {
                String[] parts = val.split(",");
                if (parts.length >= 1) {
                    try { listener.onPlayback(Integer.parseInt(parts[0].trim())); }
                    catch (Exception ignored) {}
                }
            } else if (entity == 0x00 && attrId == 0) {
                listener.onStatus("播放器：" + val);
            } else if (entity == 0x02) {
                if (attrId == 0) curArtist = val;
                else if (attrId == 1) curAlbum = val;
                else if (attrId == 2) curTitle = val;
                else if (attrId == 3) return;
                listener.onTrack(curArtist, curAlbum, curTitle);
            }
        });
    }

    public boolean isConnected() { return gatt != null; }

    public void disconnect() {
        stopScan();
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }
}
