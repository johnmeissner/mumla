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

package se.lublin.mumla.managed;

import android.content.Context;
import android.content.RestrictionsManager;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import se.lublin.mumla.Settings;

/**
 * Applies MDM managed configuration to Mumla's regular settings (SharedPreferences).
 *
 * Restriction keys are identical to Mumla's preference keys, so the value an admin sets is
 * exactly what the Settings screen would have stored. Only keys present in the policy are
 * touched; a setting removed from the policy keeps its last value but becomes editable again.
 */
public final class ManagedSettings {
    private static final String TAG = "ManagedSettings";

    public static final String KEY_LOCK_SETTINGS = "lock_managed_settings";

    private static final String PREFS = "managed_config";
    private static final String PREF_MANAGED_KEYS = "managed_setting_keys";

    enum Type { BOOL, INT, STRING }

    static final class Spec {
        final String key;
        final Type type;
        final int min, max;
        final List<String> choices; // null = free text

        Spec(String key, Type type, int min, int max, List<String> choices) {
            this.key = key;
            this.type = type;
            this.min = min;
            this.max = max;
            this.choices = choices;
        }
    }

    /** Every user-facing setting that Mumla actually reads. Keep in sync with app_restrictions.xml. */
    static final Map<String, Spec> SPECS = new LinkedHashMap<>();

    private static void bool(String key) {
        SPECS.put(key, new Spec(key, Type.BOOL, 0, 0, null));
    }

    private static void integer(String key, int min, int max) {
        SPECS.put(key, new Spec(key, Type.INT, min, max, null));
    }

    private static void choice(String key, String... values) {
        SPECS.put(key, new Spec(key, Type.STRING, 0, 0, Arrays.asList(values)));
    }

    private static void text(String key) {
        SPECS.put(key, new Spec(key, Type.STRING, 0, 0, null));
    }

    static {
        // General
        bool(Settings.PREF_CHAT_NOTIFY);
        bool(Settings.PREF_STAY_AWAKE);
        bool(Settings.PREF_USE_TTS);
        bool(Settings.PREF_SHORT_TTS_MESSAGES);
        bool(Settings.PREF_LOAD_IMAGES);
        bool(Settings.PREF_AUTO_RECONNECT);
        bool(Settings.PREF_FORCE_TCP);
        bool(Settings.PREF_USE_TOR);
        bool(Settings.PREF_START_UP_IN_PINNED_MODE);
        bool("start_on_boot"); // fork: BootReceiver
        // Authentication
        text(Settings.PREF_DEFAULT_USERNAME);
        // Audio
        choice(Settings.PREF_INPUT_METHOD, Settings.ARRAY_INPUT_METHOD_VOICE,
                Settings.ARRAY_INPUT_METHOD_PTT, Settings.ARRAY_INPUT_METHOD_CONTINUOUS);
        bool(Settings.PREF_HANDSET_MODE);
        integer(Settings.PREF_AMPLITUDE_BOOST, 0, 200);
        integer(Settings.PREF_THRESHOLD, 0, 100);
        integer(Settings.PREF_PUSH_KEY, -1, 1000); // Android KeyEvent keycode, -1 = none
        choice(Settings.PREF_HOT_CORNER_KEY, Settings.ARRAY_HOT_CORNER_NONE,
                Settings.ARRAY_HOT_CORNER_TOP_LEFT, Settings.ARRAY_HOT_CORNER_BOTTOM_LEFT,
                Settings.ARRAY_HOT_CORNER_TOP_RIGHT, Settings.ARRAY_HOT_CORNER_BOTTOM_RIGHT);
        bool(Settings.PREF_PTT_SOUND);
        bool(Settings.PREF_PUSH_BUTTON_HIDE_KEY);
        bool(Settings.PREF_PTT_TOGGLE);
        bool(Settings.PREF_HALF_DUPLEX);
        choice(Settings.PREF_INPUT_RATE, "48000", "44100", "16000", "8000");
        integer(Settings.PREF_INPUT_QUALITY, 8000, 96000); // bits per second
        choice(Settings.PREF_FRAMES_PER_PACKET, "1", "2", "4", "6");
        bool(Settings.PREF_PREPROCESSOR_ENABLED);
        choice(Settings.PREF_ECHO_CANCELLATION_METHOD, "none", "system");
        bool(Settings.PREF_DISABLE_OPUS);
        // Appearance
        choice(Settings.PREF_THEME, "system", "forceLight", "forceDark");
        choice(Settings.PREF_LANGUAGE, "system", "ar", "ca", "cs", "de", "el", "en", "es", "fi",
                "fr", "hu", "in", "it", "ja", "nb-NO", "nl", "pl", "pt", "pt-BR", "ru", "sv", "ta",
                "th", "tr", "uk", "zh-CN");
        bool(Settings.PREF_SHOW_USER_COUNT);
        integer(Settings.PREF_PTT_BUTTON_HEIGHT, 150, 1000);
        // Bluetooth PTT (fork)
        bool("bt_auto_sco");
        bool("bt_sco_on_demand");
        bool("bt_media_button_ptt");
        choice("bt_media_button_mode", "toggle", "hold");
        bool("ble_ptt_enabled");
        text("ble_ptt_device_name");
        text("ble_ptt_characteristic");
        text("ble_ptt_press_value");
        text("ble_ptt_release_value");
    }

    private ManagedSettings() {
    }

    private static Bundle restrictions(Context context) {
        RestrictionsManager rm =
                (RestrictionsManager) context.getSystemService(Context.RESTRICTIONS_SERVICE);
        Bundle b = rm != null ? rm.getApplicationRestrictions() : null;
        return b != null ? b : new Bundle();
    }

    /**
     * Writes all MDM-provided settings into SharedPreferences. Only changed values are written, so
     * preference listeners (theme, language, audio, ...) fire only on real changes.
     */
    public static synchronized void sync(Context context) {
        Bundle r = restrictions(context);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        SharedPreferences.Editor editor = prefs.edit();
        Set<String> managed = new HashSet<>();
        boolean changed = false;

        for (Spec spec : SPECS.values()) {
            if (!r.containsKey(spec.key)) {
                continue;
            }
            Object raw = r.get(spec.key);
            try {
                switch (spec.type) {
                    case BOOL: {
                        boolean v = toBool(raw);
                        if (!prefs.contains(spec.key) || prefs.getBoolean(spec.key, !v) != v) {
                            editor.putBoolean(spec.key, v);
                            changed = true;
                        }
                        break;
                    }
                    case INT: {
                        int v = Math.max(spec.min, Math.min(spec.max, toInt(raw)));
                        if (!prefs.contains(spec.key) || prefs.getInt(spec.key, v + 1) != v) {
                            editor.putInt(spec.key, v);
                            changed = true;
                        }
                        break;
                    }
                    case STRING: {
                        String v = raw == null ? "" : String.valueOf(raw).trim();
                        if (spec.choices != null && !spec.choices.contains(v)) {
                            Log.w(TAG, "Ignoring invalid value '" + v + "' for " + spec.key);
                            continue;
                        }
                        if (spec.choices == null && v.isEmpty()) {
                            continue; // empty text = not managed
                        }
                        if (!v.equals(prefs.getString(spec.key, null))) {
                            editor.putString(spec.key, v);
                            changed = true;
                        }
                        break;
                    }
                }
                managed.add(spec.key);
            } catch (RuntimeException e) {
                // ClassCastException from a pref stored with another type, or a bad number.
                Log.w(TAG, "Could not apply managed setting " + spec.key, e);
            }
        }
        if (changed) {
            editor.apply();
            Log.i(TAG, "Applied managed settings " + managed);
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(PREF_MANAGED_KEYS, managed).apply();
    }

    /** Keys whose value currently comes from MDM policy. */
    public static Set<String> getManagedKeys(Context context) {
        return Collections.unmodifiableSet(new HashSet<>(context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(PREF_MANAGED_KEYS, Collections.emptySet())));
    }

    /** True if the given preference is set by policy and users may not change it. */
    public static boolean isLocked(Context context, String key) {
        return restrictions(context).getBoolean(KEY_LOCK_SETTINGS, true)
                && getManagedKeys(context).contains(key);
    }

    private static boolean toBool(Object o) {
        if (o instanceof Boolean) return (Boolean) o;
        if (o instanceof Number) return ((Number) o).intValue() != 0;
        if (o instanceof String) {
            String s = ((String) o).trim();
            return s.equalsIgnoreCase("true") || s.equals("1") || s.equalsIgnoreCase("yes");
        }
        throw new IllegalArgumentException("not a boolean: " + o);
    }

    private static int toInt(Object o) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o instanceof String) return Integer.parseInt(((String) o).trim());
        throw new IllegalArgumentException("not an integer: " + o);
    }
}
