# REmote Watch

A standalone, local-network Wear OS remote for television and playback devices.

**v0.1.1.6 — Experimental Bluetooth LE HID gamepad.** Discover an awake Fire TV or enter its IP,
approve its certificate, and pair with the TV's on-screen PIN. Basic navigation
and play/pause are supported; volume appears when advertised by the device.
No phone companion, developer settings on the TV, ADB control, or cloud.

On Wear OS the watch can suspend Wi-Fi while a phone is connected over Bluetooth.
REmote Watch now explicitly requests the watch's own saved Wi-Fi network, waits
up to 20 seconds for acquisition, and releases it after 45 seconds of inactivity
or when the activity stops. It never routes through the phone or cellular.

Some Fire TV devices leave TCP 8080 closed until their local DIAL remote app
is activated. The remote now probes the HTTPS listener on cold/idle use and
sends an unauthenticated, bodyless POST to the fixed local DIAL port 8009 if
needed, then waits for the listener. All pairing and remote commands still
use certificate-pinned HTTPS; commands are never replayed after ambiguous
network errors.

Use **DBG** for the last 240 events (monotonic elapsed-realtime timestamps),
current memory and rolling command latency (last, mean and p95, 80 samples per
transport). Diagnostics are enabled by default and can be disabled.
**Keep Wi-Fi active (10 min)** temporarily holds an explicit Wi-Fi network request
while the app is in the foreground, including in Bluetooth HID mode. It is not
persistent, releases the network on Activity stop, and expires back to the
normal idle policy. This is a debugging aid, not a way to force Android to
retain its wireless ADB port or keep the radio active in the background.
ADB on the watch can export the app-only log (no addresses, PINs, tokens or device names):
```powershell
adb logcat -d -v threadtime -s "REmoteWatch:I" "*:S" | Out-File -Encoding utf8 D:\remotewatch-dbg.txt
```

**Bluetooth HID** is a separate, foreground-only experimental transport using the
Android HID Device API. Grant Nearby devices permission, make the watch discoverable,
and pair it as an input device from the TV (or select an already paired host).
The Galaxy Watch7 registered the HID profile and successfully controlled an
already bonded Android phone, including navigation, playback and volume.
Fire TV did not discover the visible watch. **Scan Bluetooth hosts** now performs
a bounded, user-initiated Classic inquiry from the watch and allows explicit
system bonding of a selected discoverable host. Once bonded, use Connect paired
host. A Fire TV that is not itself discoverable may not appear in the reverse scan.
Nothing automatically pairs or removes the existing phone bond.
The visibility prompt now records its result, local scan mode when available,
and bond/connection state. The screen stays awake during the temporary pairing window. Bluetooth report acceptance is not a TV acknowledgement.
Return to Fire TV preserves the existing Wi-Fi pairing.

The Bluetooth remote offers four explicitly selected **HID profiles**:
- **Standard:** original keyboard + consumer control descriptor, unchanged.
- **Keyboard only:** plain keyboard without Report IDs in Report Protocol,
  LED output, and Bluetooth Boot Protocol support if the host requests it.
- **Boot keyboard:** same basic keyboard with Report ID 1 in both modes,
  permitting Bluetooth's fixed Boot keyboard format when requested by the host.
  The host chooses the actual protocol; the app does not force Boot mode.
- **Gamepad:** standard Generic Desktop gamepad, centered axes, nullable D-pad
  hat and buttons. Only basic navigation, select, back and menu are exposed;
  the target decides what the buttons mean.

The last chosen profile is saved locally, initially Standard. Disconnect the HID
host before switching; Android must confirm unregistration before the new SDP
descriptor is registered. No automatic reconnect, unpairing or global Bluetooth
name/class change. If a target caches the previous SDP descriptor, it may need
to forget and re-pair the watch after selecting a different profile. Do not remove
the existing phone bond to test a TV. All variants log their profile and protocol.
Standard works with the OnePlus 12. Classic Gamepad was validated with a fresh
Windows 11 pairing; the TVs still disconnected and previously paired OnePlus
did not respond to alternate reports, possibly because of cached descriptors.

**Bluetooth LE HID** is a separate experimental gamepad using HID over GATT,
not the Classic HID Device API. It publishes encrypted HID, Battery and Device
Information services and advertises the HID UUID (0x1812) for up to 120 seconds.
The gamepad reports reuse the Windows-tested descriptor; report notifications
are serialized and use the neutral hat for release. No global Bluetooth name or
device-class changes, root, privileged APIs, or vendor impersonation. The
PnP ID uses the Bluetooth test/internal identifier, not a production vendor ID.

For a watch-only pairing experiment, see [Find TV via BLE](docs/TV-PAIRING.md).

For the optional TV-side LE connection and encryption test, see [TCL LE trial](docs/LE-TRIAL.md).

Select Bluetooth LE HID, then search for new controllers on the TV. Once
system-paired, use **Approve bonded host** on the watch; controls are disabled
at the backend until an encrypted subscription and explicit approval are present.
Start another visibility window with **Make BLE visible**. Old bonds/cache may
need removal on the TV, but do not delete the watch's companion-phone bond.
Leaving the activity stops advertising and blocks new input immediately. An
approved, subscribed and encrypted session gets a ten-minute grace period.
Other sessions get 30 seconds. Wear OS can still end the process. Closing
the activity or switching transports ends the session. If encryption is
unconfirmed, use Reconnect BLE to retry manually. This is a feasibility build:
Wear OS may reject advertising or hosting the standard HID service, and TV
discovery filters may require a GAP Appearance that the public advertising API
cannot set. No claim of TV compatibility or Bluetooth qualification yet.

The extended HID trace correlates attempts, time to connect, connected duration,
foreground/profile registration state, app-requested disconnects, observed ACL
events, and incoming HID control metadata (report IDs, sizes, protocol changes
and local API reply acceptance). Remote Bluetooth class and cached service UUID
presence are recorded as anonymous flags. Cached service metadata can be
incomplete; no HID report payload, MAC address or device name is logged.
The public HID callback does not expose a remote disconnect reason. A connection
without an app-requested disconnect is not proof of any particular cause.

For additional system stack events, capture a broader log if needed:
```powershell
adb logcat -d -v threadtime | Select-String 'REmoteWatch|HidDevice|btif_hd|bta_hd|bt_stack|bt_btif|A2dp' | ForEach-Object { $_.Line -replace '(?i)\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\b','[MAC]' } | Out-File -Encoding utf8 D:\remotewatch-bt-stack.txt
```
Review this system log before sharing; it can contain other identifiers or private
information. The app-only log above is preferred first.

See [roadmap, security notes and hardware test plan](docs/ROADMAP.md).

Build with JDK 17, Android SDK 36 and Gradle 8.13:

```sh
gradle :app:testDebugUnitTest :app:assembleDebug
```

### Persistent signing for in-place updates

GitHub Actions builds and uploads the debug APK on pushes and manual runs using
a dedicated, persistent PKCS#12 key. Pull requests build and run tests without
access to the key and do not upload installable APKs.

Before the first signed run, configure these repository Actions secrets and
variable:

- `REMOTEWATCH_KEYSTORE_B64`: Base64-encoded password-protected PKCS#12 file
  with a private key under alias `remotewatch`.
- `REMOTEWATCH_KEYSTORE_PASSWORD`: PKCS#12 password (also the key password).
- Actions variable `REMOTEWATCH_CERT_SHA256`: exactly 64 hexadecimal digits
  of the SHA-256 digest of the binary DER certificate exported from that key.

Generate the key only once (JDK keytool, interactive password):

```powershell
keytool -genkeypair -storetype PKCS12 -keystore D:\REmote-Watch-signing.p12 -alias remotewatch -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=REmote Watch"
```

Upload it without committing the keystore or displaying the secret. Enter the
same password interactively when gh prompts:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('D:\REmote-Watch-signing.p12')) | gh secret set REMOTEWATCH_KEYSTORE_B64 --repo stranno/REmote-Watch
gh secret set REMOTEWATCH_KEYSTORE_PASSWORD --repo stranno/REmote-Watch
keytool -exportcert -storetype PKCS12 -keystore D:\REmote-Watch-signing.p12 -alias remotewatch -file D:\REmote-Watch-signing.cer; if ($LASTEXITCODE -eq 0) { gh variable set REMOTEWATCH_CERT_SHA256 --repo stranno/REmote-Watch --body (Get-FileHash D:\REmote-Watch-signing.cer -Algorithm SHA256).Hash }
```

Keep a secure offline backup of the private key and password. Never regenerate
or replace the key for an app update. CI refuses to publish a build with
missing signing credentials or a different certificate; it verifies using
Android's apksigner. The first update from a previously installed APK signed
with an unrelated runner-generated debug key requires uninstalling it once.
Later APKs use the same application ID, increasing version codes and the same
certificate, allowing in-place updates (`adb install -r app-debug.apk`).

For local builds using this key, set `REMOTEWATCH_KEYSTORE_FILE` and
`REMOTEWATCH_KEYSTORE_PASSWORD` in the build environment. Both debug and
release use the dedicated signing key when both variables are supplied.
Without them, local debug uses the Android SDK debug key and release is unsigned.

Optional repository secrets `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID`
continue to enable build-result notifications.

Fire TV protocol reference: [Firehose Remote](https://github.com/AustrianCanvasSociety/firehose-remote)
and [its protocol documentation](https://github.com/AustrianCanvasSociety/firehose-remote/blob/main/docs/protocol.md).
This is an independent, unaffiliated project, not a fork. Fire TV and Google TV
are third-party products.
