package se.lublin.mumla.preference;

import static java.util.Objects.requireNonNull;
import static se.lublin.mumla.Settings.DEFAULT_ECHO_CANCELLATION_METHOD;
import static se.lublin.mumla.Settings.PREF_ECHO_CANCELLATION_METHOD;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import se.lublin.mumla.R;
import se.lublin.mumla.Settings;
import se.lublin.mumla.bluetooth.BlePttClient;
import se.lublin.mumla.bluetooth.BlePttLearnDialog;
import se.lublin.mumla.bluetooth.BluetoothPttController;

public class AudioSettingsFragment extends MumlaPreferenceFragment {
    private Runnable mAfterBluetoothPermission;
    private final ActivityResultLauncher<String[]> mBluetoothPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                boolean all = !result.isEmpty() && !result.containsValue(false);
                if (!all) {
                    android.widget.Toast.makeText(requireContext(), R.string.blePttPermissionDenied,
                            android.widget.Toast.LENGTH_LONG).show();
                }
                if (mAfterBluetoothPermission != null) {
                    Runnable r = mAfterBluetoothPermission;
                    mAfterBluetoothPermission = null;
                    if (all) r.run();
                }
            });

    /** Runs action once BLE permissions are granted (requesting them if needed). */
    private void withBluetoothPermission(Runnable action) {
        List<String> missing = new ArrayList<>();
        for (String p : BlePttClient.requiredPermissions()) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), p)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                missing.add(p);
            }
        }
        if (missing.isEmpty()) {
            action.run();
        } else {
            mAfterBluetoothPermission = action;
            mBluetoothPermissionLauncher.launch(missing.toArray(new String[0]));
        }
    }

    private void updateLearnSummary() {
        Preference learn = findPreference("ble_ptt_learn");
        if (learn == null) return;
        android.content.SharedPreferences prefs = getPreferenceManager().getSharedPreferences();
        String press = prefs == null ? "" : prefs.getString(BluetoothPttController.PREF_BLE_PRESS, "");
        String release = prefs == null ? "" : prefs.getString(BluetoothPttController.PREF_BLE_RELEASE, "");
        learn.setSummary(press.isEmpty() ? R.string.blePttLearnSumNone
                : release.isEmpty() ? R.string.blePttLearnSumToggle : R.string.blePttLearnSumHold);
    }

    private void setUpBluetoothPreferences() {
        Preference enable = findPreference(BluetoothPttController.PREF_BLE_ENABLED);
        if (enable != null) {
            enable.setOnPreferenceChangeListener((p, newValue) -> {
                if (Boolean.TRUE.equals(newValue)) {
                    withBluetoothPermission(() -> { });
                }
                return true;
            });
        }
        Preference learn = findPreference("ble_ptt_learn");
        if (learn != null) {
            learn.setOnPreferenceClickListener(p -> {
                withBluetoothPermission(() ->
                        BlePttLearnDialog.show(requireContext(), this::updateLearnSummary));
                return true;
            });
        }
        Preference reset = findPreference("ble_ptt_reset");
        if (reset != null) {
            reset.setOnPreferenceClickListener(p -> {
                android.content.SharedPreferences prefs = getPreferenceManager().getSharedPreferences();
                if (prefs != null) {
                    prefs.edit()
                            .remove(BluetoothPttController.PREF_BLE_ADDRESS)
                            .remove(BluetoothPttController.PREF_BLE_CHAR)
                            .remove(BluetoothPttController.PREF_BLE_PRESS)
                            .remove(BluetoothPttController.PREF_BLE_RELEASE)
                            .apply();
                }
                android.widget.Toast.makeText(requireContext(), R.string.blePttResetDone,
                        android.widget.Toast.LENGTH_SHORT).show();
                updateLearnSummary();
                return true;
            });
        }
        updateLearnSummary();
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.settings_audio, rootKey);

        ListPreference inputPreference = getPreferenceScreen().findPreference(Settings.PREF_INPUT_METHOD);
        requireNonNull(inputPreference).setOnPreferenceChangeListener((preference, newValue) -> {
            updateAudioDependents(getPreferenceScreen(), (String) newValue);
            return true;
        });

        // Scan each bitrate and determine if the device supports it
        ListPreference inputQualityPreference = getPreferenceScreen().findPreference(Settings.PREF_INPUT_RATE);
        String[] bitrateNames = new String[requireNonNull(inputQualityPreference).getEntryValues().length];
        for (int x = 0; x < bitrateNames.length; x++) {
            int bitrate = Integer.parseInt(inputQualityPreference.getEntryValues()[x].toString());
            boolean supported = AudioRecord.getMinBufferSize(bitrate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0;
            bitrateNames[x] = bitrate + "Hz" + (supported ? "" : " (unsupported)");
        }
        inputQualityPreference.setEntries(bitrateNames);

        ListPreference echoCancellationPref = findPreference(PREF_ECHO_CANCELLATION_METHOD);
        if (echoCancellationPref != null) {
            if (!AcousticEchoCanceler.isAvailable()) {
                // android.media.audiofx.AcousticEchoCanceler is unavailable
                removeListEntry(echoCancellationPref, "system");
            }
            // Fallback to default ("none") if unset, or current value is no longer available
            String current = echoCancellationPref.getValue();
            if (!se.lublin.mumla.managed.ManagedSettings.getManagedKeys(requireContext())
                    .contains(PREF_ECHO_CANCELLATION_METHOD)
                    && (current == null || !Arrays.asList(echoCancellationPref.getEntryValues()).contains(current))) {
                echoCancellationPref.setValue(DEFAULT_ECHO_CANCELLATION_METHOD);
            }
        }

        updateAudioDependents(getPreferenceScreen(), inputPreference.getValue());
        setUpBluetoothPreferences();
    }

    private void removeListEntry(ListPreference pref, String valueToRemove) {
        List<CharSequence> entries = new ArrayList<>(Arrays.asList(pref.getEntries()));
        List<CharSequence> values = new ArrayList<>(Arrays.asList(pref.getEntryValues()));
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i).toString().equals(valueToRemove)) {
                entries.remove(i);
                values.remove(i);
            }
        }
        pref.setEntries(entries.toArray(new CharSequence[0]));
        pref.setEntryValues(values.toArray(new CharSequence[0]));
    }

    private static void updateAudioDependents(PreferenceScreen screen, String inputMethod) {
        PreferenceCategory pttCategory = screen.findPreference("ptt_settings");
        PreferenceCategory vadCategory = screen.findPreference("vad_settings");
        requireNonNull(pttCategory).setEnabled(Settings.ARRAY_INPUT_METHOD_PTT.equals(inputMethod));
        requireNonNull(vadCategory).setEnabled(Settings.ARRAY_INPUT_METHOD_VOICE.equals(inputMethod));
    }
}
