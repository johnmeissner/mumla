/*
 * Copyright (C) 2026
 *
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
import android.os.Parcelable;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import se.lublin.humla.IHumlaSession;
import se.lublin.humla.model.IChannel;
import se.lublin.humla.model.Server;
import se.lublin.mumla.Settings;
import se.lublin.mumla.db.MumlaDatabase;

/**
 * Android Enterprise managed configuration ("MDM app restrictions") support.
 *
 * An EMM/MDM pushes a bundle_array of servers (see res/xml/app_restrictions.xml). Each entry is
 * written into Mumla's normal favourite-server table, including the server password, and kept in
 * sync whenever the restrictions change. Entries are tracked by their MDM "key", so renaming a
 * server or changing its host updates the existing favourite instead of creating a duplicate,
 * and removing an entry from the MDM policy removes the favourite from the device.
 *
 * Per server the policy can also list channels to pin (Mumla's "favourite channels") and a
 * channel to join automatically. Channel IDs are only known once connected, so channels are given
 * as names or paths ("Radio/Trunk") and resolved in {@link #applyOnConnected}.
 */
public final class ManagedConfig {
    private static final String TAG = "ManagedConfig";

    // Restriction keys (must match res/xml/app_restrictions.xml)
    public static final String KEY_SERVERS = "managed_servers";
    public static final String KEY_SERVER = "managed_server";
    public static final String KEY_SERVER_KEY = "key";
    public static final String KEY_SERVER_NAME = "name";
    public static final String KEY_SERVER_HOST = "host";
    public static final String KEY_SERVER_PORT = "port";
    public static final String KEY_SERVER_USERNAME = "username";
    public static final String KEY_SERVER_PASSWORD = "password";
    public static final String KEY_SERVER_PINNED_CHANNELS = "pinned_channels";
    public static final String KEY_SERVER_DEFAULT_CHANNEL = "default_channel";
    public static final String KEY_SERVER_AUTO_CONNECT = "auto_connect";
    public static final String KEY_LOCK_MANAGED = "lock_managed_servers";
    public static final String KEY_ALLOW_USER_SERVERS = "allow_user_servers";

    public static final int DEFAULT_PORT = 64738;

    // Local bookkeeping
    private static final String PREFS = "managed_config";
    private static final String PREF_SERVER_MAP = "server_map"; // {mdmKey: serverId}
    private static final String PREF_CHANNELS = "channels";     // {serverId: {pinned:[..], join:".."}}
    private static final String PREF_APPLIED_PINS = "applied_pins"; // {serverId: [channelId,..]}
    private static final String PREF_AUTO_CONNECT_ID = "auto_connect_id";

    private ManagedConfig() {
    }

    /** One server entry from the MDM policy. */
    public static final class ManagedServer {
        public final String key;
        public final String name;
        public final String host;
        public final int port;
        public final String username;
        public final String password;
        public final List<String> pinnedChannels;
        public final String defaultChannel;
        public final boolean autoConnect;

        ManagedServer(String key, String name, String host, int port, String username,
                      String password, List<String> pinnedChannels, String defaultChannel,
                      boolean autoConnect) {
            this.key = key;
            this.name = name;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
            this.pinnedChannels = pinnedChannels;
            this.defaultChannel = defaultChannel;
            this.autoConnect = autoConnect;
        }
    }

    private static Bundle getRestrictions(Context context) {
        RestrictionsManager rm =
                (RestrictionsManager) context.getSystemService(Context.RESTRICTIONS_SERVICE);
        if (rm == null) {
            return new Bundle();
        }
        Bundle b = rm.getApplicationRestrictions();
        return b != null ? b : new Bundle();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** True if an MDM has pushed any managed configuration to this app. */
    public static boolean isManaged(Context context) {
        return !getRestrictions(context).isEmpty();
    }

    /** Whether users are blocked from editing/deleting MDM-provided servers. Default: locked. */
    public static boolean isLocked(Context context) {
        return getRestrictions(context).getBoolean(KEY_LOCK_MANAGED, true);
    }

    /** Whether users may add/see their own (non-MDM) servers. Default: allowed. */
    public static boolean allowUserServers(Context context) {
        return getRestrictions(context).getBoolean(KEY_ALLOW_USER_SERVERS, true);
    }

    /** True if the given favourite was created from MDM policy. */
    public static boolean isManagedServer(Context context, long serverId) {
        return readServerMap(context).containsValue(serverId);
    }

    public static boolean isEditable(Context context, Server server) {
        return server == null || !isManagedServer(context, server.getId()) || !isLocked(context);
    }

    /** Parses the server list from the current restrictions. */
    public static List<ManagedServer> readServers(Context context) {
        List<ManagedServer> result = new ArrayList<>();
        Bundle restrictions = getRestrictions(context);
        Parcelable[] entries = restrictions.getParcelableArray(KEY_SERVERS);
        if (entries == null) {
            return result;
        }
        Set<String> seenKeys = new HashSet<>();
        for (Parcelable p : entries) {
            if (!(p instanceof Bundle)) {
                continue;
            }
            Bundle b = (Bundle) p;
            String host = trim(b.getString(KEY_SERVER_HOST));
            if (TextUtils.isEmpty(host)) {
                Log.w(TAG, "Skipping managed server without host");
                continue;
            }
            int port = b.getInt(KEY_SERVER_PORT, DEFAULT_PORT);
            if (port <= 0 || port > 65535) {
                port = DEFAULT_PORT;
            }
            String key = trim(b.getString(KEY_SERVER_KEY));
            if (TextUtils.isEmpty(key)) {
                // Fall back to host:port so entries without an explicit key still sync sanely.
                key = host.toLowerCase(Locale.ROOT) + ":" + port;
            }
            if (!seenKeys.add(key)) {
                Log.w(TAG, "Skipping duplicate managed server key " + key);
                continue;
            }
            String name = trim(b.getString(KEY_SERVER_NAME));
            if (TextUtils.isEmpty(name)) {
                name = host;
            }
            String password = b.getString(KEY_SERVER_PASSWORD);
            result.add(new ManagedServer(key, name, host, port,
                    trim(b.getString(KEY_SERVER_USERNAME)),
                    TextUtils.isEmpty(password) ? null : password,
                    splitChannels(b.getString(KEY_SERVER_PINNED_CHANNELS)),
                    trim(b.getString(KEY_SERVER_DEFAULT_CHANNEL)),
                    b.getBoolean(KEY_SERVER_AUTO_CONNECT, false)));
        }
        return result;
    }

    /**
     * Brings the favourite-server table in line with the MDM policy. Safe to call often; it is a
     * no-op when nothing changed. Must not be called on a thread that holds the database open in
     * a transaction.
     */
    public static synchronized void sync(Context context, MumlaDatabase db) {
        ManagedSettings.sync(context);
        List<ManagedServer> managed = readServers(context);
        Map<String, Long> map = readServerMap(context);
        Map<Long, Server> existing = new HashMap<>();
        for (Server s : db.getServers()) {
            existing.put(s.getId(), s);
        }

        Map<String, Long> newMap = new LinkedHashMap<>();
        JSONObject channels = new JSONObject();
        String defaultUsername = Settings.getInstance(context).getDefaultUsername();
        long autoConnectId = -1;

        for (ManagedServer m : managed) {
            Long id = map.get(m.key);
            Server server = id != null ? existing.get(id) : null;
            if (server == null) {
                String username = TextUtils.isEmpty(m.username) ? defaultUsername : m.username;
                server = new Server(-1, m.name, m.host, m.port, username, m.password);
                db.addServer(server);
                Log.i(TAG, "Added managed server " + m.key);
            } else {
                // MDM wins for everything it specifies. If the policy leaves username empty we
                // keep whatever the user chose, so a shared policy can be used by many people.
                String username = TextUtils.isEmpty(m.username) ? server.getUsername() : m.username;
                if (!TextUtils.equals(server.getName(), m.name)
                        || !TextUtils.equals(server.getHost(), m.host)
                        || server.getPort() != m.port
                        || !TextUtils.equals(server.getUsername(), username)
                        || !TextUtils.equals(emptyToNull(server.getPassword()), m.password)) {
                    server.setName(m.name);
                    server.setHost(m.host);
                    server.setPort(m.port);
                    server.setUsername(username);
                    server.setPassword(m.password);
                    db.updateServer(server);
                    Log.i(TAG, "Updated managed server " + m.key);
                }
            }
            newMap.put(m.key, server.getId());
            if (m.autoConnect && autoConnectId == -1) {
                autoConnectId = server.getId(); // first auto_connect entry wins
            }
            try {
                JSONObject c = new JSONObject();
                c.put("pinned", new JSONArray(m.pinnedChannels));
                if (!TextUtils.isEmpty(m.defaultChannel)) {
                    c.put("join", m.defaultChannel);
                }
                channels.put(String.valueOf(server.getId()), c);
            } catch (JSONException e) {
                Log.w(TAG, e);
            }
        }

        // Remove favourites whose MDM entry disappeared.
        for (Map.Entry<String, Long> e : map.entrySet()) {
            if (!newMap.containsKey(e.getKey())) {
                Server s = existing.get(e.getValue());
                if (s != null) {
                    db.removeServer(s); // also clears its pinned channels, tokens, etc.
                    Log.i(TAG, "Removed managed server " + e.getKey());
                }
            }
        }

        JSONObject mapJson = new JSONObject();
        try {
            for (Map.Entry<String, Long> e : newMap.entrySet()) {
                mapJson.put(e.getKey(), e.getValue());
            }
        } catch (JSONException e) {
            Log.w(TAG, e);
        }
        prefs(context).edit()
                .putString(PREF_SERVER_MAP, mapJson.toString())
                .putString(PREF_CHANNELS, channels.toString())
                .putLong(PREF_AUTO_CONNECT_ID, autoConnectId)
                .apply();
    }

    /**
     * Returns the managed favourite marked auto_connect (first one in the policy), or null.
     * Call after {@link #sync}.
     */
    public static Server getAutoConnectServer(Context context, MumlaDatabase db) {
        long id = prefs(context).getLong(PREF_AUTO_CONNECT_ID, -1);
        if (id < 0 || !isManagedServer(context, id)) {
            return null;
        }
        for (Server s : db.getServers()) {
            if (s.getId() == id) {
                return s;
            }
        }
        return null;
    }

    /** Filters the favourites list according to {@link #KEY_ALLOW_USER_SERVERS}. */
    public static List<Server> filterVisible(Context context, List<Server> servers) {
        if (allowUserServers(context)) {
            return servers;
        }
        Map<String, Long> map = readServerMap(context);
        List<Server> visible = new ArrayList<>();
        for (Server s : servers) {
            if (map.containsValue(s.getId())) {
                visible.add(s);
            }
        }
        return visible;
    }

    /**
     * Pins the MDM-configured channels and joins the default channel. Call once the session is
     * synchronized (HumlaObserver#onConnected).
     */
    public static void applyOnConnected(Context context, Server server, IHumlaSession session,
                                        MumlaDatabase db) {
        if (server == null || session == null || !server.isSaved()) {
            return;
        }
        long serverId = server.getId();
        JSONObject cfg = readChannelConfig(context).optJSONObject(String.valueOf(serverId));
        if (cfg == null) {
            return;
        }
        IChannel root = session.getRootChannel();
        if (root == null) {
            return;
        }

        // Pinned channels. Remember which IDs *we* pinned, so channels removed from the policy
        // get unpinned again, while pins the user made themselves are left alone.
        JSONObject appliedAll = readJson(context, PREF_APPLIED_PINS);
        Set<Integer> previouslyApplied = new HashSet<>();
        JSONArray prev = appliedAll.optJSONArray(String.valueOf(serverId));
        if (prev != null) {
            for (int i = 0; i < prev.length(); i++) {
                previouslyApplied.add(prev.optInt(i));
            }
        }
        Set<Integer> wanted = new HashSet<>();
        JSONArray pinned = cfg.optJSONArray("pinned");
        if (pinned != null) {
            for (int i = 0; i < pinned.length(); i++) {
                String path = pinned.optString(i);
                IChannel c = findChannel(root, path);
                if (c == null) {
                    Log.w(TAG, "Managed pinned channel not found: " + path);
                    continue;
                }
                wanted.add(c.getId());
                if (!db.isChannelPinned(serverId, c.getId())) {
                    db.addPinnedChannel(serverId, c.getId());
                }
            }
        }
        for (Integer id : previouslyApplied) {
            if (!wanted.contains(id) && db.isChannelPinned(serverId, id)) {
                db.removePinnedChannel(serverId, id);
            }
        }
        try {
            appliedAll.put(String.valueOf(serverId), new JSONArray(wanted));
        } catch (JSONException e) {
            Log.w(TAG, e);
        }
        prefs(context).edit().putString(PREF_APPLIED_PINS, appliedAll.toString()).apply();

        // Default channel
        String join = cfg.optString("join", null);
        if (!TextUtils.isEmpty(join)) {
            IChannel target = findChannel(root, join);
            if (target == null) {
                Log.w(TAG, "Managed default channel not found: " + join);
            } else {
                IChannel current = session.getSessionChannel();
                if (current == null || current.getId() != target.getId()) {
                    session.joinChannel(target.getId());
                }
            }
        }
    }

    /**
     * Resolves a channel by path ("Parent/Child", case-insensitive, relative to root; a leading
     * "/" or the root channel's own name is accepted). A single name that isn't a direct child
     * of root is searched for anywhere in the tree.
     */
    static IChannel findChannel(IChannel root, String path) {
        if (root == null || TextUtils.isEmpty(path)) {
            return null;
        }
        String[] parts = path.trim().split("/");
        List<String> segs = new ArrayList<>();
        for (String p : parts) {
            if (!p.trim().isEmpty()) {
                segs.add(p.trim());
            }
        }
        if (segs.isEmpty()) {
            return root;
        }
        if (segs.get(0).equalsIgnoreCase(root.getName()) && segs.size() > 1) {
            segs.remove(0);
        }
        IChannel c = root;
        for (String seg : segs) {
            IChannel next = null;
            for (IChannel sub : c.getSubchannels()) {
                if (sub != null && seg.equalsIgnoreCase(sub.getName())) {
                    next = sub;
                    break;
                }
            }
            c = next;
            if (c == null) {
                break;
            }
        }
        if (c == null && segs.size() == 1) {
            c = searchTree(root, segs.get(0));
        }
        return c;
    }

    private static IChannel searchTree(IChannel root, String name) {
        for (IChannel sub : root.getSubchannels()) {
            if (sub == null) continue;
            if (name.equalsIgnoreCase(sub.getName())) return sub;
            IChannel found = searchTree(sub, name);
            if (found != null) return found;
        }
        return null;
    }

    /** Channel lists are separated by newlines or ';' (commas are allowed inside names). */
    static List<String> splitChannels(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String part : s.split("[;\\n\\r]+")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static Map<String, Long> readServerMap(Context context) {
        Map<String, Long> map = new HashMap<>();
        JSONObject o = readJson(context, PREF_SERVER_MAP);
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            map.put(k, o.optLong(k));
        }
        return map;
    }

    private static JSONObject readChannelConfig(Context context) {
        return readJson(context, PREF_CHANNELS);
    }

    private static JSONObject readJson(Context context, String pref) {
        try {
            return new JSONObject(prefs(context).getString(pref, "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private static String emptyToNull(String s) {
        return TextUtils.isEmpty(s) ? null : s;
    }
}
