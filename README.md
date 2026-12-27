# REmote Watch

A standalone, local-network Wear OS remote for television and playback devices.

**v0.1.4** — Fire TV and Google TV / Android TV, with multiple saved devices.
Discover a TV on Wi-Fi or enter its private IPv4 address, then pair using its
on-screen code. The home card is a full circular remote: eight sectors for
directions, Back, Home, options and play/pause, plus OK in the centre.

Swipe from inside the disc (not the bezel): right for Media, left for Apps,
down for My devices, up for Settings. Return by tapping a card's heading or
swiping horizontally inside it. The device name opens My devices; the small
status strip opens all cards and Last status. Native edge gestures are not
excluded. These are in-app pages, not system-installed Wear Tiles.

Rotate the bezel/crown on Remote or Media to adjust TV volume when advertised.
The first use checks support if unknown. Settings can reverse direction;
other cards keep their usual list navigation. The bounded volume queue is
dropped on inactivity, cancellation or failure, never replayed.

**Apps** saves up to 12 user-selected favourites per TV. Fire TV can request
its reported installed app catalogue using Browse installed apps and launch
by package ID; not every firmware returns every built-in app. Google TV uses
Remote v2 app links: package names are mapped to market launch links, which
may instead open the Play Store on some devices. For Google TV prefer a
publisher-provided deep link if the package launch fails. Remote v2 has no
installed-app catalogue. Both can pin a manually entered ID; Relay, Kodi and
Stremio are optional presets, not assumed installed. Press a pinned app to
launch; long-press or Manage pinned apps to unpin. No catalog polling, icon
downloads, ADB, TV-side companion or cloud. A successful socket write is not
proof that an app opened.

A selected TV is remembered, but selecting it does not open a connection.
The watch requests its own saved Wi-Fi network on input, discovery or an
explicit connection check. It waits up to 20 seconds for acquisition, uses
only that network, and releases it after 15 seconds of inactivity or immediately
when the screen turns off, the app becomes noninteractive, or the activity stops.
Google TV's authenticated TLS session is also closed on switch or idle.
The first command after a release can take longer. No background polling,
foreground service, wake lock or forced Wi-Fi state.

**Ongoing activity** is enabled by default for a selected remote (allow
notifications if asked). Wear OS can keep the remote visible or offer a
watch-face shortcut to return to it. End the session using **Stop ongoing
activity** or the notification's **End session** action. The resident
notification does not maintain the TV connection.

Some Fire TV devices leave TCP 8080 closed until their local DIAL remote app
is activated. The remote probes the HTTPS listener on cold/idle use and sends
an unauthenticated, bodyless POST to the fixed local DIAL port 8009 if needed.
All Fire TV pairing and commands use certificate-pinned HTTPS. Google TV uses
its per-TV Android Keystore identity and pinned server public key. Inputs
are never replayed after ambiguous network errors.

Use **DBG** for the last 240 events (monotonic elapsed-realtime timestamps),
memory and rolling command latency (last, mean and p95, 80 samples per transport).
Diagnostics are enabled by default and can be disabled. **Keep Wi-Fi active
(10 min)** overrides the idle timeout only with the screen active, and ends
when the screen goes dark or the app stops. It is not a way to force Android
to retain its wireless ADB port.

The experimental Bluetooth transports, TV-side Probe and their research are
preserved on the separate `experimental/bluetooth` branch at the pre-0.1.3
revision. They are not built or requested by the main application.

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
