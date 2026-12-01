package com.gathin.tvhome;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.UUID;

/**
 * remote_battery_warning: a pill when a connected Bluetooth LE remote reports a low battery.
 *
 * Android 9 does not report an LE remote's level through BluetoothDevice, so the level is read from the
 * remote's own Battery Service: one GATT read, at most once an hour, only while Home is in front, then the
 * connection is closed (the remote's HID link is the system's and stays up).
 */
final class RemoteBattery {
    private static final String TAG = "RemoteBattery";
    static final String KEY = "remote_battery_warning";
    private static final UUID BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");
    private static final long EVERY_MS = 60 * 60 * 1000L;
    private static final long TIMEOUT_MS = 15 * 1000L;

    /** Kept across Home rebuilds (recreate) so a rebuild does not read again. */
    private static long lastRead = -EVERY_MS;
    private static int lastLevel = -1;

    private final Context ctx;
    private final TextView pill;
    private final int threshold;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt;
    private final Runnable giveUp = this::close;

    private RemoteBattery(Context ctx, TextView pill, int threshold) {
        this.ctx = ctx.getApplicationContext();
        this.pill = pill;
        this.threshold = threshold;
    }

    /** null when the switch is 0 (config.xml or theme) or the layout has no pill. */
    static RemoteBattery create(Context ctx, TextView pill) {
        if (pill == null) return null;
        int threshold = threshold(ctx);
        return threshold <= 0 ? null : new RemoteBattery(ctx, pill, threshold);
    }

    static int threshold(Context ctx) {
        int t = ctx.getResources().getInteger(R.integer.remote_battery_warning);
        JSONObject theme = NowPlaying.readTheme(new File(ctx.getFilesDir(), Config.FILE_NAME));
        if (theme != null) {
            Object v = theme.opt(KEY);
            if (v instanceof Number) t = ((Number) v).intValue();
        }
        return Math.max(0, Math.min(100, t));
    }

    /** True when a level is low enough to show: known, and at or under the threshold. */
    static boolean low(int level, int threshold) {
        return level >= 0 && threshold > 0 && level <= threshold;
    }

    /** Home came to the front: show the last level, and read a new one when the last is an hour old. */
    void onResume() {
        render();
        if (gatt == null && SystemClock.elapsedRealtime() - lastRead >= EVERY_MS) read();
    }

    void onPause() {
        close();
    }

    private void render() {
        if (low(lastLevel, threshold)) {
            pill.setText(ctx.getString(R.string.remote_battery, lastLevel));
            pill.setContentDescription(ctx.getString(R.string.remote_battery_full, lastLevel));
            pill.setVisibility(View.VISIBLE);
        } else {
            pill.setVisibility(View.GONE);
        }
    }

    @SuppressLint("MissingPermission")   // BLUETOOTH is a normal permission up to Android 11; a refusal is caught
    private void read() {
        try {
            BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            BluetoothDevice remote = remote(bm.getConnectedDevices(BluetoothProfile.GATT));
            // Some stacks list an HID-over-GATT remote only as bonded: fall back to a bonded LE input device.
            if (remote == null) remote = remote(new java.util.ArrayList<>(adapter.getBondedDevices()));
            if (remote == null) return;
            lastRead = SystemClock.elapsedRealtime();
            gatt = remote.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE);
            handler.postDelayed(giveUp, TIMEOUT_MS);
        } catch (SecurityException e) {
            Log.i(TAG, "Bluetooth not allowed: " + e.getMessage());
        }
    }

    /** The first bonded LE device in the list that looks like an input device (a remote, a gamepad). */
    @SuppressLint("MissingPermission")
    private static BluetoothDevice remote(List<BluetoothDevice> devices) {
        for (BluetoothDevice d : devices) {
            if (d.getBondState() != BluetoothDevice.BOND_BONDED || d.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue;
            android.bluetooth.BluetoothClass c = d.getBluetoothClass();
            boolean input = c == null || c.getMajorDeviceClass() == android.bluetooth.BluetoothClass.Device.Major.PERIPHERAL
                    || c.getMajorDeviceClass() == android.bluetooth.BluetoothClass.Device.Major.UNCATEGORIZED;
            if (input) return d;
        }
        return null;
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED && !g.discoverServices()) handler.post(RemoteBattery.this::close);
            else if (state == BluetoothProfile.STATE_DISCONNECTED) handler.post(RemoteBattery.this::close);
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService s = g.getService(BATTERY_SERVICE);
            BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(BATTERY_LEVEL);
            if (c == null || !g.readCharacteristic(c)) handler.post(RemoteBattery.this::close);
        }

        @Override
        @SuppressWarnings("deprecation")   // the byte[] callback is API 33; this one is what Android 9 calls
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            Integer level = status == BluetoothGatt.GATT_SUCCESS
                    ? c.getIntValue(BluetoothGattCharacteristic.FORMAT_UINT8, 0) : null;
            handler.post(() -> {
                if (level != null && level >= 0 && level <= 100) lastLevel = level;
                close();
                render();
            });
        }
    };

    @SuppressLint("MissingPermission")
    private void close() {
        handler.removeCallbacks(giveUp);
        if (gatt == null) return;
        try {
            gatt.close();
        } catch (SecurityException ignored) {
            // nothing more to release
        }
        gatt = null;
    }
}
