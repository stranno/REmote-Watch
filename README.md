# REmote Watch

A standalone, local-network Wear OS remote for television and playback devices.

**v0.1.17** — Fire TV and Google TV / Android TV, with multiple saved devices.
Discover a TV on Wi-Fi or enter its private IPv4 address, then pair using its
on-screen code. The home card is a full circular remote: eight sectors for
directions, Back, Home, Cards and play/pause, plus OK in the centre.

Tap the Cards (▦) sector to reach Media, Apps, My TVs, Settings and Relay playback.
The TV options key remains in Media. Return by tapping a page's heading.
The device name opens My TVs; the status strip opens Last status.
Optional interior swipes on the remote: right-to-left for Media, up for
Settings and down for My TVs. Left-to-right is never captured by REmote.
On secondary pages, a leftward swipe returns to Remote by default; vertical
swipes scroll lists. Settings > Controls > Gestures lets you turn all gestures off or
assign each supported swipe to any card (or Disabled). The tap selector
remains available regardless of gesture settings.
These are in-app pages, not system-installed Wear Tiles.

Rotate the bezel/crown on Remote, Media or Relay playback to adjust TV volume when advertised.
The first use checks support if unknown. Settings → Controls can reverse direction;
other cards keep their usual list navigation. The bounded volume queue is
dropped on inactivity, cancellation or failure, never replayed.

**Apps** saves up to 12 user-selected favourites per TV. Fire TV can request
its reported installed app catalogue using Browse installed apps and launch
by package ID; not every firmware returns every built-in app. Google TV uses
Remote v2 app links: package names are mapped to HTTPS Play launch links with
an explicit Play Store resolver, replacing the older market launch links.
If an app is missing the TV may open its store listing. Support depends on
the TV's installed resolver and firmware. Netflix, YouTube and Prime Video
deep-link presets bypass package lookup. More known direct links are available
for Plex, Disney+, Twitch, Spotify and Emby (support varies by app/firmware).
On Google TV only, enable **IDs via Relay** per TV to route existing package
pins through Relay 0.1.25+ using `relay://launch?id=<package>`; Relay itself opens
with `relay://open`. Enable Remote app launches and authorize apps locally on
the TV first. Direct links are unchanged; no TV-side listener or catalog
transfer is involved. Fire TV continues to launch by package ID.
If a link is rejected, Diagnostics records the
TV's error code when available. Remote v2 has no
installed-app catalogue. Both can pin a manually entered ID; Relay, Kodi and
Stremio are optional presets, not assumed installed. Press a pinned app to
launch; long-press or Manage pinned apps to edit, reorder or unpin. No catalog polling, icon
downloads, ADB or cloud; the optional Relay integration uses only its local link handler. A successful socket write is not
proof that an app opened.

**Relay playback (Relay v0.1.26+)** is an independent per-TV pairing.
On the TV, open Relay → General settings → Watch playback → Pair watch.
On the selected watch TV, open Cards → Relay playback → Pair watch.
Compare the displayed public-key fingerprint (all four groups) before entering
the six-digit PIN. Start playback, then tap Refresh. Relay listens only for
the active player (or the explicit short pairing window) over pinned TLS.
The watch stores the credential separately, encrypted with Android Keystore.

The Relay card displays remaining time at playback speed, local time, estimated
end, progress and play/pause. The chapter list contains numeric markers from
simple Matroska chapters encountered during normal reads, with chapter seek
only when supported. No extra download, names, ordered/nested chapters or MP4
chapter parsing yet. While the card is resumed and screen on, poll every 12 s
after a successful reply; interpolate locally each second, stop on screen-off,
navigation or failure, and refresh explicitly or on return. The Ongoing
activity can display a clearly approximate native countdown from the last
snapshot, without a wake lock or background network polling; external changes
while asleep are not reflected until the next refresh. The existing remote
protocols and launcher integration remain independent.

Selecting a TV starts a connection check. Restoring the saved selection is passive.
The watch requests its own saved Wi-Fi network on input, discovery or an
explicit connection check. It waits up to 20 seconds for acquisition, uses
only that network, and releases it after 15 seconds of inactivity or immediately
when the screen turns off, the app becomes noninteractive, or the activity stops.
Google TV's authenticated TLS session is also closed on switch or idle.
The first command after a release can take longer. No background polling,
foreground service, wake lock or forced Wi-Fi state.

**Ongoing activity** is enabled by default for a selected remote (allow
notifications if asked). Wear OS can keep the remote visible or offer a
watch-face shortcut to return to it. Use **Settings → Session → End session now** or the
notification's **End session** action. The default idle timeout is 15 minutes.
Choose 1, 5, 10, 15, 30 or 60 minutes in **Settings → Session → Ongoing timeout**.
For known playing media, the estimate expires five minutes after the expected
end, with a 24-hour limit per snapshot. The resident
notification does not maintain the TV connection.

Some Fire TV devices leave TCP 8080 closed until their local DIAL remote app
is activated. The remote probes the HTTPS listener on cold/idle use and sends
an unauthenticated, bodyless POST to the fixed local DIAL port 8009 if needed.
All Fire TV pairing and commands use certificate-pinned HTTPS. Google TV uses
its per-TV Android Keystore identity and pinned server public key. Inputs
are never replayed after ambiguous network errors.

Use **Diagnostics** for the last 240 events (monotonic elapsed-realtime timestamps),
memory and rolling command latency (last, mean and p95, 80 samples per transport).
Diagnostics are enabled by default and can be disabled. **Keep Wi-Fi active
(10 min)** overrides the idle timeout only with the screen active, and ends
when the screen goes dark or the app stops. It is not a way to force Android
to retain its wireless ADB port.

Fire TV and Google TV use Wi-Fi exclusively. The watch app requests no
Bluetooth permissions. Earlier research remains on `experimental/bluetooth`.

### Persistent signing for in-place updates

GitHub Actions builds and uploads debug and release candidate APKs on pushes and manual runs using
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

### Languages and connection diagnostics

The watch follows the system language (English fallback, Spanish, French,
German, Italian and Portuguese). Technical diagnostics remain in English.
Diagnostics measures successful key taps through UI re-enablement, grouped by
whether a Wi-Fi lease already existed. Compare p50 and p95 on the same watch.
A lease does not guarantee a live TLS session. Volume discovery is deferred
outside the first navigation command.

If Google TV closes TLS during startup, check the selected TV before confirming
a new pairing. A closed connection alone cannot prove that the TV forgot
the watch. Relay credentials can follow a replacement pairing only when
the saved TV fingerprint matches.

### Reviewed releases

A normal push runs tests, debug lint and both builds. Actions checks both
signing certificates and stores the optimized APK with SHA256SUMS in
REmote-Watch-candidate. Artifacts expire. A build creates no release or tag.

After reviewing the candidate on the watch, use Actions → Publish reviewed
Wear OS candidate → Run workflow on main. Enter the exact tag (including v),
the successful main push run ID and the reviewed APK SHA-256. The workflow
checks the commit, version and digest and publishes the same binary with
generated notes and checksums. Existing tags are rejected. If publication
fails after tag creation, inspect the tag before retrying.

### Dial feedback

The black dial uses local vector paths. Its hit areas are unchanged.
The dot by the TV name indicates the last local operation (accent when idle,
amber while busy, coral after failure). It is not a continuous connection test.
Key vibration follows system haptics. Switch vibration and animations off in
Settings. Turn on Show latency in Diagnostics to see individual send times.

Hold a TV in My TVs to rename, move or forget it. Its platform is shown
under its name. Reordering preserves the active TV. The Relay shortcut
uses a recent playback estimate without making a network request.
Settings groups TV management, Controls, Appearance, Session, Diagnostics
and About. Touch the heading to return to the dial.

Favorites use a two-column grid with local badges. Hold a tile to change
its name or target, move it one position in reading order, or remove it.
Settings → Appearance offers six accent colors, animations and timing.

### Relay playback display

When duration is known, the perimeter arc shows the fraction already played.
Remaining time, estimated end and playback controls appear first. Scroll for
position, chapters when available, and Settings · Relay to re-pair or forget.
The current protocol provides neither a media title nor arbitrary relative seeks.

### Audio and subtitle selection (Relay 0.1.27 or newer)

Start playback, open Cards → Relay and scroll to Audio or Subtitles. Tap
a supported track to select it or choose Subtitles off. Reopen to see
the active selection. Available metadata includes the language, codec,
channel count and roles such as forced subtitles or commentary. Entries
are numbered within the chosen type. Track titles and subtitle data stay
on the TV. Lists are requested on demand, in pages of 24 up to 120 per type.

Selections apply to the current player. If the episode, track list or
selection changes on the TV, refresh and reopen the menu. The existing
pairing and playback commands still work with Relay 0.1.26.
