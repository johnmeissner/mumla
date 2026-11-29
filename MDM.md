# Managed configuration (MDM / Android Enterprise)

This fork of Mumla supports Android
[managed configurations](https://developer.android.com/work/managed-configurations)
("app restrictions"). An EMM/MDM can push favourite servers, including
the **server password**, plus channels to pin and a channel to join on
connect. The schema lives in `app/src/main/res/xml/app_restrictions.xml`
and is published via the `android.content.APP_RESTRICTIONS` meta-data in
the manifest, so consoles such as Google Admin / AMAPI, Intune,
Workspace ONE, Headwind MDM, etc. can render a form for it.

## Keys

| Key | Type | Default | Meaning |
|---|---|---|---|
| `managed_servers` | bundle_array | – | List of servers (see below). |
| `lock_managed_servers` | bool | `true` | Hide *Edit* / *Delete* for managed servers. |
| `allow_user_servers` | bool | `true` | If `false`: only managed servers are listed, *Add server* and *Quick connect* are hidden, and connecting to any non-managed server (public list, `mumble://` links) is refused. |

Each `managed_servers` entry (`managed_server` bundle):

| Key | Type | Meaning |
|---|---|---|
| `key` | string | Stable ID for the entry. Change anything else and the existing favourite is updated in place. If omitted, `host:port` is used. |
| `name` | string | Display name (defaults to host). |
| `host` | string | **Required.** Hostname or IP. |
| `port` | integer | Default `64738`. |
| `username` | string | Optional. If empty, a new entry uses the user's default username, and an existing entry keeps the username the user set. |
| `password` | string | Server password, stored with the favourite and sent on connect. |
| `pinned_channels` | string | Channel names or paths separated by `;` or new lines, e.g. `Radio;Trunk;All Call` or `Sites/De Pere`. Pinned automatically each time you connect. |
| `default_channel` | string | Channel name or path to join right after connecting (also after an automatic reconnect). |
| `auto_connect` | bool | Default `false`. Connect to this server when the app starts, then join `default_channel`. If several entries set it, the first one wins. |

### Behaviour

* Policy is applied at app start, whenever the app comes to the foreground,
  and immediately when `ACTION_APPLICATION_RESTRICTIONS_CHANGED` arrives.
* Managed favourites are tracked by `key`. Removing an entry from the
  policy removes that favourite (and its pinned channels/tokens) from the
  device. Favourites the user created are never touched.
* The MDM wins: if the server is unlocked and a user edits it, the next
  sync puts the policy values back.
* Auto-connect happens once per app launch (not on screen rotation or when
  returning to the app), and is skipped if Mumla is already connected or
  reconnecting, or if the app was opened from a `mumble://` link. The
  first time, Android will still ask the user for microphone permission.
* Channel lookup is case-insensitive. A path is resolved from the root
  channel (a leading `/` or the root's own name is fine). A single name
  that isn't a direct child of root is searched for anywhere in the tree.
* Channels pinned by policy are unpinned again if removed from the policy;
  pins the user added themselves are left alone.

## Example (AMAPI / Google Play managed configuration JSON)

```json
{
  "managed_servers": [
    {
      "key": "radiomesh",
      "name": "Radiomesh",
      "host": "mumble.radiomesh.me",
      "port": 64738,
      "password": "s3cret",
      "pinned_channels": "Local;Radio;Trunk;All Call;Crivitz;De Pere",
      "default_channel": "Local",
      "auto_connect": true
    }
  ],
  "lock_managed_servers": true,
  "allow_user_servers": false
}
```

## Testing without an MDM

Install Google's [Test DPC](https://github.com/googlesamples/android-testdpc),
set up a work profile or device owner, then use *Manage app
restrictions* → pick Mumla → add the keys above. Alternatively, as device
owner, any DPC that calls `DevicePolicyManager.setApplicationRestrictions()`
works.

## Notes

* The password is stored the same way Mumla stores manually-entered
  server passwords (in the app's private SQLite DB). Managed
  configuration values themselves are held by the OS and are only
  readable by the app.
* Managed configuration is per package name. This fork's application ID
  is **`me.radiomesh.mumla`** (`.donation` / `.beta` suffixes for those
  flavors), so target that in your MDM. It installs side-by-side with
  upstream Mumla and does not receive its updates or data. The Java
  package/`namespace` stays `se.lublin.mumla` to keep upstream merges easy.
