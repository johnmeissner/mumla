/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package se.lublin.mumla.bluetooth;

import android.Manifest;
import android.annotation.SuppressLint;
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
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.UUID;

/**
 * Minimal BLE GATT client for Bluetooth speaker mics / PTT buttons (e.g. BTECH BS-22).
 *
 * It finds the device (saved address, then bonded devices by name, then a BLE scan by name),
 * connects, subscribes to every notify/indicate characteristic and reports each notification to
 * the {@link Listener}. Interpretation (which characteristic/value means "PTT pressed") is left
 * to the caller, because the vendor protocol is undocumented. Reconnects automatically.
 *
 * All Listener callbacks are delivered on the main thread.
 */
@SuppressLint("MissingPermission") // checked in hasPermissions()
public class BlePttClient {
    private static final String TAG = "BlePttClient";
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final long RECONNECT_DELAY_MS = 5000;
    private static final long SCAN_TIMEOUT_MS = 15000;

    public interface Listener {
        /** Human readable status for UI/logging. */
        void onStatus(String status);

        /** All subscriptions are in place; notifications will now be delivered. */
        void onReady(BluetoothDevice device);

        void onNotification(UUID characteristic, byte[] value);
    }

    private final Context mContext;
    private final String mNameMatch;
    private final String mAddress;
    private final Listener mListener;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<BluetoothGattDescriptor> mPendingSubscriptions = new ArrayDeque<>();

    private BluetoothGatt mGatt;
    private BluetoothLeScanner mScanner;
    private boolean mScanning;
    private volatile boolean mStopped = true;
    private final Runnable mConnectRunnable = this::connectOrSearch;

    /**
     * @param nameMatch case-insensitive substring of the device name, e.g. "BS-22"
     * @param address   known MAC address, or null/empty to search by name
     */
    public BlePttClient(Context context, String nameMatch, String address, Listener listener) {
        mContext = context.getApplicationContext();
        mNameMatch = nameMatch == null ? "" : nameMatch.trim();
        mAddress = address == null ? "" : address.trim();
        mListener = listener;
    }

    /** Runtime permissions needed to connect to (and, if needed, scan for) the mic. */
    public static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN};
        }
        // Connecting to a bonded device needs no runtime permission before Android 12;
        // scanning needs location.
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(mContext, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canConnect() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT);
    }

    private boolean canScan() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? granted(Manifest.permission.BLUETOOTH_SCAN)
                : granted(Manifest.permission.ACCESS_FINE_LOCATION);
    }

    public void start() {
        mStopped = false;
        mHandler.post(mConnectRunnable);
    }

    public void stop() {
        mStopped = true;
        mHandler.removeCallbacksAndMessages(null);
        stopScan();
        if (mGatt != null) {
            try {
                mGatt.disconnect();
                mGatt.close();
            } catch (RuntimeException e) {
                Log.w(TAG, e);
            }
            mGatt = null;
        }
    }

    private void status(String s) {
        Log.i(TAG, s);
        mHandler.post(() -> mListener.onStatus(s));
    }

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) mContext.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm != null ? bm.getAdapter() : null;
    }

    private boolean nameMatches(String name) {
        return name != null && !mNameMatch.isEmpty()
                && name.toLowerCase(Locale.ROOT).contains(mNameMatch.toLowerCase(Locale.ROOT));
    }

    private void retryLater() {
        if (!mStopped) {
            mHandler.removeCallbacks(mConnectRunnable);
            mHandler.postDelayed(mConnectRunnable, RECONNECT_DELAY_MS);
        }
    }

    private void connectOrSearch() {
        if (mStopped || mGatt != null || mScanning) {
            return;
        }
        BluetoothAdapter adapter = adapter();
        if (adapter == null) {
            status("Bluetooth not available");
            return;
        }
        if (!canConnect()) {
            status("Bluetooth permission not granted");
            return;
        }
        if (!adapter.isEnabled()) {
            status("Bluetooth is off");
            retryLater();
            return;
        }
        try {
            if (!mAddress.isEmpty() && BluetoothAdapter.checkBluetoothAddress(mAddress)) {
                connect(adapter.getRemoteDevice(mAddress));
                return;
            }
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                if (nameMatches(d.getName())) {
                    connect(d);
                    return;
                }
            }
        } catch (SecurityException e) {
            status("Bluetooth permission not granted");
            return;
        }
        startScan(adapter);
    }

    private void startScan(BluetoothAdapter adapter) {
        if (mNameMatch.isEmpty()) {
            status("No device name configured");
            return;
        }
        if (!canScan()) {
            status("Not paired; scan permission needed to find \"" + mNameMatch + "\"");
            retryLater();
            return;
        }
        mScanner = adapter.getBluetoothLeScanner();
        if (mScanner == null) {
            retryLater();
            return;
        }
        status("Searching for \"" + mNameMatch + "\"…");
        mScanning = true;
        try {
            mScanner.startScan(mScanCallback);
        } catch (SecurityException e) {
            mScanning = false;
            status("Bluetooth scan permission not granted");
            return;
        }
        mHandler.postDelayed(() -> {
            if (mScanning) {
                stopScan();
                status("\"" + mNameMatch + "\" not found; retrying");
                retryLater();
            }
        }, SCAN_TIMEOUT_MS);
    }

    private void stopScan() {
        if (mScanning && mScanner != null) {
            try {
                mScanner.stopScan(mScanCallback);
            } catch (RuntimeException e) {
                Log.w(TAG, e);
            }
        }
        mScanning = false;
    }

    private final ScanCallback mScanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice d = result.getDevice();
            String name = result.getScanRecord() != null ? result.getScanRecord().getDeviceName() : null;
            if (name == null) {
                try {
                    name = d.getName();
                } catch (SecurityException ignored) {
                }
            }
            if (mScanning && nameMatches(name)) {
                stopScan();
                mHandler.post(() -> connect(d));
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            mScanning = false;
            status("Scan failed (" + errorCode + ")");
            retryLater();
        }
    };

    private void connect(BluetoothDevice device) {
        if (mStopped) {
            return;
        }
        String name;
        try {
            name = device.getName();
        } catch (SecurityException e) {
            name = null;
        }
        status("Connecting to " + (TextUtils.isEmpty(name) ? device.getAddress() : name) + "…");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            mGatt = device.connectGatt(mContext, false, mGattCallback, BluetoothDevice.TRANSPORT_LE);
        } else {
            mGatt = device.connectGatt(mContext, false, mGattCallback);
        }
        if (mGatt == null) {
            retryLater();
        }
    }

    private final BluetoothGattCallback mGattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                status("Connected, discovering services…");
                gatt.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                gatt.close();
                mHandler.post(() -> {
                    if (mGatt == gatt) {
                        mGatt = null;
                    }
                    if (!mStopped) {
                        status("Disconnected; reconnecting");
                        retryLater();
                    }
                });
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("Service discovery failed (" + status + ")");
                gatt.disconnect();
                return;
            }
            synchronized (mPendingSubscriptions) {
                mPendingSubscriptions.clear();
                for (BluetoothGattService s : gatt.getServices()) {
                    for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                        int p = c.getProperties();
                        if ((p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                                | BluetoothGattCharacteristic.PROPERTY_INDICATE)) == 0) {
                            continue;
                        }
                        gatt.setCharacteristicNotification(c, true);
                        BluetoothGattDescriptor d = c.getDescriptor(CCCD);
                        if (d != null) {
                            mPendingSubscriptions.add(d);
                        }
                    }
                }
            }
            writeNextSubscription(gatt);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            writeNextSubscription(gatt);
        }

        // Android 13+ also invokes this deprecated overload (with the value set on the
        // characteristic), so implementing only this one covers every API level.
        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            final byte[] value = v == null ? new byte[0] : v.clone();
            final UUID uuid = c.getUuid();
            mHandler.post(() -> {
                if (!mStopped) {
                    mListener.onNotification(uuid, value);
                }
            });
        }
    };

    @SuppressWarnings("deprecation")
    private void writeNextSubscription(BluetoothGatt gatt) {
        BluetoothGattDescriptor d;
        synchronized (mPendingSubscriptions) {
            d = mPendingSubscriptions.poll();
        }
        if (d == null) {
            status("Ready");
            final BluetoothDevice device = gatt.getDevice();
            mHandler.post(() -> mListener.onReady(device));
            return;
        }
        boolean indicate = (d.getCharacteristic().getProperties()
                & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
        d.setValue(indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        if (!gatt.writeDescriptor(d)) {
            writeNextSubscription(gatt); // skip it, keep going
        }
    }

    public static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        }
        return sb.toString();
    }

    /** Lower-case hex without separators; "*" kept as prefix-wildcard marker. */
    public static String normalizeHex(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f*]", "");
    }

    /** Matches a value against a hex pattern; a trailing "*" means "starts with". */
    public static boolean matches(String pattern, byte[] value) {
        String p = normalizeHex(pattern);
        if (p.isEmpty()) {
            return false;
        }
        String hex = toHex(value);
        if (p.endsWith("*")) {
            return hex.startsWith(p.substring(0, p.length() - 1));
        }
        return hex.equals(p);
    }
}
