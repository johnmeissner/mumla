package se.lublin.mumla.preference;

import static java.util.Objects.requireNonNull;

import android.os.Bundle;

import androidx.preference.Preference;

import info.guardianproject.netcipher.proxy.OrbotHelper;
import se.lublin.mumla.R;

public class GeneralSettingsFragment extends MumlaPreferenceFragment {
    private static final String USE_TOR_KEY = "useTor";

    /** On Android 10+, offer the overlay permission that lets the app open itself at boot. */
    private void setUpStartOnBoot() {
        Preference boot = getPreferenceScreen().findPreference(se.lublin.mumla.app.BootReceiver.PREF_START_ON_BOOT);
        if (boot == null) return;
        boot.setOnPreferenceChangeListener((p, newValue) -> {
            if (Boolean.TRUE.equals(newValue)
                    && !se.lublin.mumla.app.BootReceiver.canStartFromBackground(requireContext())) {
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                        .setTitle(se.lublin.mumla.R.string.startOnBootOverlayTitle)
                        .setMessage(se.lublin.mumla.R.string.startOnBootOverlayMsg)
                        .setPositiveButton(se.lublin.mumla.R.string.startOnBootOverlayOpen, (d, w) -> {
                            try {
                                startActivity(new android.content.Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:" + requireContext().getPackageName())));
                            } catch (RuntimeException ignored) {
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
            return true;
        });
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.settings_general, rootKey);

        Preference useOrbotPreference = getPreferenceScreen().findPreference(USE_TOR_KEY);
        requireNonNull(useOrbotPreference).setEnabled(OrbotHelper.isOrbotInstalled(requireContext()));
        setUpStartOnBoot();
    }
}
