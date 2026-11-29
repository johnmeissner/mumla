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

package se.lublin.mumla.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.preference.PreferenceManager;

import se.lublin.mumla.R;
import se.lublin.mumla.managed.ManagedSettings;

/**
 * Opens the app after the device boots (and after an app update) when "Start at boot" is on.
 * Combined with an MDM server marked auto_connect, the device is back on the radio net without
 * user interaction.
 *
 * Android 14+ forbids starting a microphone foreground service from BOOT_COMPLETED, so we open
 * the activity instead, which connects normally. Android 10+ only lets a background app open an
 * activity if it holds "Display over other apps"; without it we post a notification to tap.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";
    public static final String PREF_START_ON_BOOT = "start_on_boot";
    private static final String CHANNEL_ID = "startup";
    private static final int NOTIFICATION_ID = 4242;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        // Apply MDM policy first: it may be what turns start_on_boot on.
        ManagedSettings.sync(context);
        if (!PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_START_ON_BOOT, false)) {
            return;
        }
        Log.i(TAG, "Starting app after " + action);

        Intent launch = new Intent(context, MumlaActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

        if (canStartFromBackground(context)) {
            try {
                context.startActivity(launch);
                return;
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not open app from background", e);
            }
        }
        showTapToStartNotification(context, launch);
    }

    public static boolean canStartFromBackground(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                || android.provider.Settings.canDrawOverlays(context);
    }

    private static void showTapToStartNotification(Context context, Intent launch) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel chan = new NotificationChannel(CHANNEL_ID,
                    context.getString(R.string.bootChannelName), NotificationManager.IMPORTANCE_HIGH);
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(chan);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(context, 0, launch, flags);
        NotificationCompat.Builder b = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_notify)
                .setContentTitle(context.getString(R.string.bootNotificationTitle))
                .setContentText(context.getString(R.string.bootNotificationText))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, b.build());
        } catch (SecurityException e) {
            Log.w(TAG, "No notification permission; cannot prompt to start", e);
        }
    }
}
