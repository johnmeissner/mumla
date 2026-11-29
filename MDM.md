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

## App settings

Every setting from Mumla's Settings screens can be enforced too. The
restriction key is the same as Mumla's own preference key, and only the
keys present in the policy are applied, so you can manage just a few. If
a setting is later removed from the policy, it keeps its last value but
the user can change it again.

| Key | Type | Values (app default) |
|---|---|---|
| `lock_managed_settings` | bool | Grey out policy-set settings in the app (`true`). |
| **General** | | |
| `chatNotify` | bool | Chat notifications (`true`) |
| `stay_awake` | bool | Keep screen on while connected (`false`) |
| `useTts` | bool | Read chat messages aloud (`true`) |
| `shortTtsMessages` | bool | Short text-to-speech messages (`false`) |
| `load_images` | bool | Load images in chat (`true`) |
| `autoReconnect` | bool | Reconnect automatically (`true`) |
| `forceTcp` | bool | TCP only, no UDP voice (`false`) |
| `useTor` | bool | Connect via Orbot/Tor; needs Orbot installed (`false`) |
| `startUpInPinnedMode` | bool | Open pinned-channels view after connecting (`false`) |
| **Authentication** | | |
| `defaultUsername` | string | Username for new servers (`Mumla_User`). Empty = not managed. |
| **Audio** | | |
| `audioInputMethod` | choice | `voiceActivity`, `ptt`, `continuous` (`voiceActivity`) |
| `handset_mode` | bool | Use earpiece instead of speaker (`false`) |
| `inputVolume` | integer | Mic volume %, 0–200 (`100`) |
| `vadThreshold` | integer | Voice activity threshold, 0–100 (`50`) |
| `talkKey` | integer | PTT hardware keycode ([KeyEvent](https://developer.android.com/reference/android/view/KeyEvent) constant), `-1` = none (`-1`) |
| `hotCorner` | choice | `none`, `topLeft`, `bottomLeft`, `topRight`, `bottomRight` (`none`) |
| `ptt_sound` | bool | Click sound on PTT (`false`) |
| `hidePtt` | bool | Hide on-screen PTT button (`false`) |
| `togglePtt` | bool | PTT button toggles instead of hold (`false`) |
| `half_duplex` | bool | Mute playback while transmitting (`false`) |
| `input_quality` | choice | Sample rate: `48000`, `44100`, `16000`, `8000` (`48000`) |
| `input_bitrate` | integer | Opus bitrate in bit/s, 8000–96000 (`40000`) |
| `audio_per_packet` | choice | Frames per packet: `1`, `2`, `4`, `6` = 10/20/40/60 ms (`2`) |
| `preprocessor_enabled` | bool | Noise suppression/AGC preprocessor (`true`) |
| `echo_cancellation_method` | choice | `none`, `system` (`none`) |
| `disableOpus` | bool | Disable Opus codec (`false`) |
| **Appearance** | | |
| `theme` | choice | `system`, `forceLight`, `forceDark` (`system`) |
| `language` | choice | `system` or a language tag: `ar ca cs de el en es fi fr hu in it ja nb-NO nl pl pt pt-BR ru sv ta th tr uk zh-CN` (`system`) |
| `show_user_count` | bool | Show user count per channel (`false`) |
| `pttButtonHeight` | integer | On-screen PTT button height, 150–1000 (`150`) |
| **Bluetooth PTT** | | |
| `bt_auto_sco` | bool | Route audio through a connected Bluetooth headset/speaker mic automatically (`false`) |
| `bt_media_button_ptt` | bool | Headset play/pause/call button is PTT, also with the screen off (`false`) |
| `bt_media_button_mode` | choice | `toggle` (press to start/stop) or `hold` (`toggle`) |
| `ble_ptt_enabled` | bool | Connect to a Bluetooth LE speaker mic such as the BTECH BS-22 (`false`) |
| `ble_ptt_device_name` | string | Device name to look for, substring match (`BS-22`) |
| `ble_ptt_characteristic` | string | PTT characteristic UUID (from *Learn PTT button*) |
| `ble_ptt_press_value` | string | Hex value on press; trailing `*` = prefix match |
| `ble_ptt_release_value` | string | Hex value on release; empty = each press toggles |

Integers are clamped to their range, and invalid choice values are
ignored (logged under the `ManagedSettings` tag). The three "channel list"
appearance options (row height, colorize, color threshold) aren't
included because current Mumla never reads them. Client certificates
can't be pushed this way; generate or import them on the device.

## Bluetooth speaker mics (BTECH BS-22)

The BS-22 connects to phones two ways, and the app supports both:

1. **Audio (microphone and speaker):** pair the mic in Android's Bluetooth
   settings and turn on `bt_auto_sco`. While connected to a server, Radio
   then routes voice through the mic automatically.
2. **PTT button:** BTECH doesn't publish the protocol, so the app learns it:
   * Turn on *Settings → Audio → Bluetooth LE speaker mic*, then tap
     *Learn PTT button*. Turn the mic on, wait for the prompt, then press,
     hold and release PTT, and tap *Save*. The dialog shows every
     notification it receives, so if the BS-22 reports PTT some other way
     you can see it there.
   * To roll this out to many devices, learn it once and push the same
     `ble_ptt_characteristic`, `ble_ptt_press_value` and
     `ble_ptt_release_value` with `ble_ptt_enabled: true` through MDM. Each
     device then finds its own mic by name.
   * If your mic instead sends a headset media button (play/pause) for PTT,
     use `bt_media_button_ptt` instead.

PTT only transmits when the input method is push-to-talk
(`audioInputMethod: "ptt"`). On Android 12+ the app asks for the
"Nearby devices" permission the first time it connects; device-owner MDMs
can pre-grant `BLUETOOTH_CONNECT` and `BLUETOOTH_SCAN`.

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
  "allow_user_servers": false,
  "audioInputMethod": "ptt",
  "talkKey": 79,
  "autoReconnect": true,
  "stay_awake": true,
  "lock_managed_settings": true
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

## Builds and monthly updates

* `.github/workflows/build.yml` builds an APK on every push (artifact
  `mumla-apk`).
* `.github/workflows/upstream-sync.yml` runs at 09:17 UTC on the 1st of
  each month (or from the Actions tab → *Run workflow*). It merges
  `quite/mumla` `master` into this branch, builds, and publishes a GitHub
  Release `radiomesh-<version>` with the APK. If nothing changed since the
  last release it doesn't publish a duplicate. If the merge conflicts, it
  opens an issue (when Issues are enabled) and fails, which GitHub emails
  you about.
* Scheduled workflows only run from the repository's **default branch**,
  so `mdm-managed-servers` must be the default branch.
* For APKs that install as **updates** over each other (needed for MDM
  rollouts), add these repository secrets (Settings → Secrets and
  variables → Actions). Without them, CI builds debug APKs with a
  throwaway key.

  | Secret | Value |
  |---|---|
  | `SIGNING_KEYSTORE_BASE64` | `base64 -w0 radiomesh-release.jks` |
  | `SIGNING_KEYSTORE_PASSWORD` | keystore password |
  | `SIGNING_KEY_ALIAS` | key alias, e.g. `radiomesh` |
  | `SIGNING_KEY_PASSWORD` | key password (may equal the keystore password) |

  Create the keystore once and keep an offline backup. If you lose it,
  devices must uninstall and reinstall to take new builds:

  ```
  keytool -genkeypair -v -keystore radiomesh-release.jks -alias radiomesh \
    -keyalg RSA -keysize 4096 -validity 10000
  ```
