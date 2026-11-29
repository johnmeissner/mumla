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

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import androidx.preference.PreferenceManager;

import java.util.UUID;

/**
 * Bluetooth push-to-talk support, owned by MumlaService:
 *
 * <ul>
 *   <li>Headset/media buttons as PTT, also with the screen off, via a MediaSession.</li>
 *   <li>Automatically route audio through a connected Bluetooth headset (SCO).</li>
 *   <li>BLE speaker mics such as the BTECH BS-22, via {@link BlePttClient} and a learned
 *       press/release pattern.</li>
 * </ul>
 */
public class BluetoothPttController implements BlePttClient.Listener {
    private static final String TAG = "BluetoothPtt";

    // Preference keys (also MDM restriction keys)
    public static final String PREF_AUTO_SCO = "bt_auto_sco";
    public static final String PREF_MEDIA_BUTTON_PTT = "bt_media_button_ptt";
    public static final String PREF_MEDIA_BUTTON_MODE = "bt_media_button_mode"; // hold | toggle
    public static final String PREF_BLE_ENABLED = "ble_ptt_enabled";
    public static final String PREF_BLE_NAME = "ble_ptt_device_name";
    public static final String PREF_BLE_ADDRESS = "ble_ptt_address";
    public static final String PREF_BLE_CHAR = "ble_ptt_characteristic";
    public static final String PREF_BLE_PRESS = "ble_ptt_press_value";
    public static final String PREF_BLE_RELEASE = "ble_ptt_release_value";

    public static final String DEFAULT_BLE_NAME = "BS-22";
    public static final String MODE_HOLD = "hold";
    public static final String MODE_TOGGLE = "toggle";

    /** What the controller needs from the service. All calls happen on the main thread. */
    public interface Host {
        boolean isSessionConnected();

        void pttDown();

        void pttUp();

        void pttToggle();

        boolean isBluetoothScoOn();

        void startBluetoothSco();
    }

    private final Context mContext;
    private final Host mHost;
    private final SharedPreferences mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final AudioManager mAudioManager;

    private MediaSession mMediaSession;
    private BlePttClient mBle;
    private boolean mBlePressed;
    private Object mAudioDeviceCallback; // AudioDeviceCallback, API 23+

    public BluetoothPttController(Context context, Host host) {
        mContext = context;
        mHost = host;
        mPrefs = PreferenceManager.getDefaultSharedPreferences(context);
        mAudioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    public static boolean isBluetoothPref(String key) {
        return key != null && (key.startsWith("bt_") || key.startsWith("ble_ptt_"));
    }

    /** Server session became usable. */
    public void onConnected() {
        updateMediaSession();
        updateBle();
        updateAutoSco();
        maybeStartSco();
    }

    /** Server session ended. */
    public void onDisconnected() {
        releaseMediaSession();
        releaseAutoSco();
        releaseBle();
    }

    /** A bt_ / ble_ preference changed. */
    public void reconfigure() {
        if (!mHost.isSessionConnected()) {
            return;
        }
        releaseBle();
        onConnected();
    }

    public void release() {
        releaseMediaSession();
        releaseBle();
        releaseAutoSco();
    }

    // ---- Media buttons ---------------------------------------------------------------

    private boolean isPttKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                return true;
            default:
                // Also honour the key chosen in Settings → Audio → PTT key.
                return keyCode == mPrefs.getInt(se.lublin.mumla.Settings.PREF_PUSH_KEY, -1)
                        && keyCode > 0;
        }
    }

    private void updateMediaSession() {
        boolean want = mPrefs.getBoolean(PREF_MEDIA_BUTTON_PTT, false);
        if (!want) {
            releaseMediaSession();
            return;
        }
        if (mMediaSession != null) {
            return;
        }
        mMediaSession = new MediaSession(mContext, "RadioPtt");
        mMediaSession.setCallback(new MediaSession.Callback() {
            @Override
            @SuppressWarnings("deprecation")
            public boolean onMediaButtonEvent(Intent intent) {
                KeyEvent ev = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (ev == null || !isPttKey(ev.getKeyCode())) {
                    return super.onMediaButtonEvent(intent);
                }
                boolean toggle = MODE_TOGGLE.equals(
                        mPrefs.getString(PREF_MEDIA_BUTTON_MODE, MODE_TOGGLE));
                if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                    if (toggle) mHost.pttToggle();
                    else mHost.pttDown();
                } else if (ev.getAction() == KeyEvent.ACTION_UP && !toggle) {
                    mHost.pttUp();
                }
                return true;
            }
        }, mHandler);
        //noinspection deprecation (needed before API 26)
        mMediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mMediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                // "Playing" so the system routes media buttons to us rather than a music app.
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .build());
        mMediaSession.setActive(true);
        Log.i(TAG, "Media button PTT active");
    }

    private void releaseMediaSession() {
        if (mMediaSession != null) {
            mMediaSession.setActive(false);
            mMediaSession.release();
            mMediaSession = null;
        }
    }

    // ---- Automatic Bluetooth headset audio (SCO) ------------------------------------

    private boolean scoHeadsetPresent() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            //noinspection deprecation
            return mAudioManager.isBluetoothScoAvailableOffCall();
        }
        for (AudioDeviceInfo d : mAudioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return true;
            }
        }
        return false;
    }

    private void maybeStartSco() {
        if (!mPrefs.getBoolean(PREF_AUTO_SCO, false) || !mHost.isSessionConnected()) {
            return;
        }
        try {
            if (!mHost.isBluetoothScoOn() && scoHeadsetPresent()) {
                Log.i(TAG, "Bluetooth headset present, enabling SCO audio");
                mHost.startBluetoothSco();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not enable Bluetooth audio", e);
        }
    }

    private void updateAutoSco() {
        if (!mPrefs.getBoolean(PREF_AUTO_SCO, false)) {
            releaseAutoSco();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && mAudioDeviceCallback == null) {
            AudioDeviceCallback cb = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                    for (AudioDeviceInfo d : added) {
                        if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                            // Give the headset a moment to finish connecting.
                            mHandler.postDelayed(BluetoothPttController.this::maybeStartSco, 1500);
                            return;
                        }
                    }
                }
            };
            mAudioManager.registerAudioDeviceCallback(cb, mHandler);
            mAudioDeviceCallback = cb;
        }
    }

    private void releaseAutoSco() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && mAudioDeviceCallback != null) {
            mAudioManager.unregisterAudioDeviceCallback((AudioDeviceCallback) mAudioDeviceCallback);
        }
        mAudioDeviceCallback = null;
    }

    // ---- BLE speaker mic ---------------------------------------------------------------

    private void updateBle() {
        if (!mPrefs.getBoolean(PREF_BLE_ENABLED, false)) {
            releaseBle();
            return;
        }
        if (mBle != null) {
            return;
        }
        mBle = new BlePttClient(mContext,
                mPrefs.getString(PREF_BLE_NAME, DEFAULT_BLE_NAME),
                mPrefs.getString(PREF_BLE_ADDRESS, ""), this);
        mBle.start();
    }

    private void releaseBle() {
        if (mBle != null) {
            mBle.stop();
            mBle = null;
        }
        if (mBlePressed) {
            mBlePressed = false;
            mHost.pttUp();
        }
    }

    @Override
    public void onStatus(String status) {
        Log.i(TAG, "BLE: " + status);
    }

    @Override
    public void onReady(BluetoothDevice device) {
        // Remember the device so we connect directly next time.
        if (mPrefs.getString(PREF_BLE_ADDRESS, "").isEmpty()) {
            mPrefs.edit().putString(PREF_BLE_ADDRESS, device.getAddress()).apply();
        }
    }

    @Override
    public void onNotification(UUID characteristic, byte[] value) {
        String wantChar = mPrefs.getString(PREF_BLE_CHAR, "");
        if (wantChar.isEmpty() || !characteristic.toString().equalsIgnoreCase(wantChar.trim())) {
            return;
        }
        String press = mPrefs.getString(PREF_BLE_PRESS, "");
        String release = mPrefs.getString(PREF_BLE_RELEASE, "");
        if (BlePttClient.matches(press, value)) {
            if (BlePttClient.normalizeHex(release).isEmpty()) {
                mHost.pttToggle(); // press-only device: each press toggles
            } else if (!mBlePressed) {
                mBlePressed = true;
                mHost.pttDown();
            }
        } else if (BlePttClient.matches(release, value) && mBlePressed) {
            mBlePressed = false;
            mHost.pttUp();
        }
    }
}
