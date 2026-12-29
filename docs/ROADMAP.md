# REmote Watch roadmap

## Goal
An independent, local-only Wear OS remote. Phone companion not required.
One interface, several protocol adapters. Initial hardware: Galaxy Watch7,
Amazon Fire TV Stick (including older Fire OS), TCL Google TV, and Relay.

## v0.1.0 — Fire TV protocol proof of concept
- Native Java Android Activity tailored to a round watch and no runtime libraries.
- Private IPv4 input; direct Wi-Fi network selection. TV must be awake.
- Inspect certificate, explicit trust-on-first-use, then require its exact SHA-256
  leaf fingerprint for every request. No general-purpose TLS bypass; no redirects.
- Request PIN, verify PIN, check token, store pairing using Android Keystore AES-GCM.
- D-pad, OK, Back, Home, Menu and play/pause. Volume controls only when the TV
  advertises support; status or basic controls if capability query fails.
- Bodyless atomic press commands: observed on Fire OS 6 and another stick,
  but test OK and D-pad on the actual device. This avoids stranded keyDown.
- One active request only; no background polling, no wakelock, no cloud,
  no broad network scanner, no television-side installation. (DIAL HTTP was added in v0.1.0.2.)
- Build and unit-test workflow with optional Telegram result notification.

## v0.1.0.1 — Wi-Fi acquisition hotfix
- Request direct Wi-Fi through ConnectivityManager rather than merely enumerating
  already-active networks. Wear OS may suspend Wi-Fi while connected to a phone.
- Bound acquisition to 20 seconds, release on Activity stop or after 45 seconds
  of user inactivity, and reacquire on demand. No process-wide routing changes.
- Wi-Fi readiness and acquisition time shown after certificate inspection.
- Test pairing with Bluetooth remaining enabled on the Galaxy Watch7.

## v0.1.0.2 — DIAL activation hotfix
- A test on real Fire TV hardware established that TCP 8080 was closed while
  8009 was reachable; POST /apps/FireTVRemote returned 201 and opened 8080.
- Probe TCP 8080 on the cold/idle path; activate via DIAL only if necessary,
  wait at most eight seconds for the TCP listener, then proceed with pinned TLS.
- At v0.1.0.2 the cleartext activation endpoint is fixed to a private IPv4 address, port 8009,
  and /apps/FireTVRemote; no redirects, PIN, pairing token, or API key.
- Never repeat a potentially processed TV control POST automatically. After an
  I/O failure, wake on the next explicit operation instead.
- Numeric IP entry uses four octet fields, with decimal canonicalization.
- No DIAL polling or persistent keepalive; no changes to Telegram CI.

## v0.1.1 — Diagnostics and discovery
- Bounded SSDP/DIAL discovery, manual IPv4 fallback, opt-out diagnostics.
- The experimental Bluetooth research and detailed intermediate revision notes
  remain in the `experimental/bluetooth` branch.
- Persistent signing added in v0.1.1.2; retain the dedicated key across versions.

## Google TV / Android TV goals (implemented in 0.1.2–0.1.2.1)
- Remote v2 discovery (mDNS _androidtvremote2._tcp), PIN pairing on 6467, command
  channel over TLS on 6466, protobuf framing, device identity / client certificate.
- Validate against TCL Google TV, including power/volume and app-specific
  capability differences.
- No ADB, no developer options, no resident TV application.

## Future — Relay integration
- Design optional first-party LAN control endpoint in Relay, authenticated by
  user-approved short-code pairing and encrypted transport.
- Player status, title, time/progress, toggle play/pause, skip +/-10 s, subtitles,
  audio track and return to library. Never expose Telegram credentials.
- No changes to Relay until the general remote is proven.

## Future — Wear UX
- Multi-device picker, last-device launch, haptics, configurable button layout,
  optional tile/complication, usability with rotary input, proper localization.
- Measure battery drainage and cold/warm action latency; suspend network activity
  when remote not active. Reconnection without background polling.

## Acceptance test for v0.1.0
1. Keep Fire TV awake. Find its IPv4 in its network settings/router.
2. Connect Watch7 to the same Wi-Fi; if necessary temporarily disconnect Bluetooth
   so the watch keeps a Wi-Fi connection. Local client isolation must be off.
3. Build the APK via Actions and install on the watch (development adb for install
   only; no ADB/permissions required on the Fire TV).
4. Open REmote Watch, enter Fire TV IP, inspect/approve certificate, then enter
   the four digits shown on that television.
5. Check every D-pad press, OK, Back, Home, Menu and play/pause. Volume appears
   only if reported supported.
6. Close and reopen: no repeat PIN should be needed.
7. Disconnect watch Wi-Fi: command should report failure without silently switching
   to LTE or leaving a key held. Reconnect and use Check connection.
8. Test timeout with TV asleep, and report actual Watch7 / Fire OS versions.
9. If the certificate changes, the app must fail closed until explicit re-pairing.

## Protocol notes and security limitations
- Firehose Remote (MIT): https://github.com/AustrianCanvasSociety/firehose-remote
- Its protocol research: https://github.com/AustrianCanvasSociety/firehose-remote/blob/main/docs/protocol.md
- FireTVRest: https://github.com/SLC-Josh/FireTVRest
- Google Remote v2 research starting point: https://github.com/tronikos/androidtvremote2
- The Fire TV REST protocol is private and not guaranteed across models or updates.
- The initial certificate approval is TOFU, not verified by a trusted CA; an
  attacker already controlling the LAN at first pairing could impersonate the TV.
  Pair only on a trusted network. No PIN/token is sent during certificate inspection.
- No general public certificate trust is installed; changing certificate requires
  user approval, fresh PIN pairing, and token verification.
- Single stored pairing in 0.1.0; pairing another replaces it only after success.
- Initial version needs hardware validation. No APK size, latency, or compatibility
  promises yet. The pinned certificate may need renewal if the target rotates it.

## Multiple Wi-Fi devices and Android TV Remote v2 (0.1.2)
- Prioritize Wi-Fi over further experimental transport investigation.
- Migrate the original encrypted Fire TV pairing to a multi-device AES-GCM
  registry, keeping its token and certificate fingerprint. A successful
  registry write removes the old record. The selected ID survives process
  restarts. Add, rename, switch, change IPv4, re-pair, or forget devices
  individually; old pairings are not replaced until a new pairing succeeds.
- Google TV: discover _androidtvremote2._tcp on the directly requested watch
  Wi-Fi (Android 13+); manual private IPv4 is supported on all app-supported
  releases. Pair over TLS on 6467 using the six-character on-screen hex code.
  One RSA client key per TV in AndroidKeyStore; pin the server's public key
  after the code proves its identity. Never send the code or key to a cloud
  service. Remote TLS session on 6466 handles configuration, capabilities,
  server ping and discrete Android keycodes; only request volume controls
  when advertised. The single selected session is closed on switch, Wi-Fi
  idle release, or activity stop. Do not retry an ambiguously sent key.
- Protocol references: https://github.com/tronikos/androidtvremote2 (Apache-2.0;
  pairing.py, remote.py, polo.proto, remotemessage.proto, base.py), and
  https://android.googlesource.com/platform/external/google-tv-pairing-protocol/
  A minimal independently written varint/protobuf subset avoids adding a
  serialization runtime; source references and protocol field names are
  retained in the code. No dependency on ADB, a phone app, or TV-side Probe.
- Discovery is a bounded explicit operation. Manual IP remains the fallback;
  saved addresses are not silently reassigned on DHCP changes.
- DBG separates Fire TV HTTP completion times, Google TV socket write times
  (not render/ack times).
- Existing APK signing and CI/Telegram settings stay unchanged.
- Verify in this order on actual hardware:
  1. Update over 0.1.1.11 without uninstalling; the saved Fire TV appears
     immediately and still controls the TV.
  2. Add device -> Discover Google TV, or Google TV manual IP. Enter TV
     code; expect GTV_PAIR CODE_REQUESTED, ACCEPTED and GTV_REMOTE READY.
  3. Test D-pad, Back/Home, play/pause, volume (if supported). Switch
     Fire TV -> Google TV -> Fire TV; no new code should be needed.
  4. Close/reopen app and verify last selected device persists. Leave remote
     idle for 45 s, then issue a new key. Check that the selected TV reconnects.
  5. Rename one device; forget only a deliberately expendable pairing.
- Unverified on real TVs: OEM Remote Service availability, discovery on
  Samsung Wear OS, Keystore TLS client authentication and server key
  continuity across pairing/control ports. No hardware testing yet.

## Google TV client TLS signing compatibility (0.1.2.1)
- Watch7 log confirms mDNS discovery returned one TV. RSA key generation
  succeeded, but Conscrypt CryptoUpcalls.rsaSignDigestWithPrivateKey failed
  before the pairing code with KeyMint INCOMPATIBLE_PADDING_MODE (-11).
  KeyMint requested padding NONE and digest NONE (PD1, D0).
- Permit those authorizations for newly generated per-TV RSA signing keys.
  AndroidKeyStore's private-key RSA/ECB/NoPadding Cipher maps encryption mode
  to SIGN; leave key purposes SIGN | VERIFY, with no encryption/decryption
  purposes. TLS, code verification and server public-key pinning are unchanged.
  References: AOSP AndroidKeyStoreRSACipherSpi and KeyMint IKeyMintDevice.aidl.
- Run a local, synthetic raw RSA signing/verification check during pairing
  before connecting; log GTV_KEY RAW_SIGN_OK or RAW_SIGN_FAILED. Log GTV_TLS
  PAIR/REMOTE TCP_CONNECT, HANDSHAKE, OK or FAILED (class names only).
  Failed pairing attempts still delete only their temporary identity.
- Update without uninstalling; no changes to Fire TV records, application
  signing, existing Google TV identities or the persistent device registry.
  Verified by the user on the Galaxy Watch7 and TCL Google TV.


## v0.1.3 — Resident remote, switch safety and energy use
- Preserve the complete pre-update source on `experimental/bluetooth`. Remove
  both experimental transports, TV-side Probe, their permissions and tests from main.
- Separate selection from connection; no TV request on app launch, resume or
  device switch. Cache volume capabilities per device; discover on first use
  or refresh using Check connection.
- Invalidate selected Google TV session synchronously, close its TLS socket on
  a dedicated worker with idempotent shutdown. Avoid close while holding the
  session lock. Log UI callback exceptions without private data.
- Post an official Wear OS Ongoing Activity for the selected remote. No foreground
  service, wake lock, periodic notification refresh or background network polling.
  The user can end the notification independently of the remote.
- Release explicit Wi-Fi and Google TV session after 15 seconds idle or when
  the watch becomes noninteractive, even if the Activity remains visible.
  Debug lease also ends when the screen goes dark. A subsequent input reacquires
  Wi-Fi as needed. In-flight requests are bounded and never replayed.
- Test switching Fire TV / TCL repeatedly; screen off/on after 5 s and 20 s;
  return via the Ongoing Activity; compare warm/cold DBG times and watch battery.
- Retain the same application ID, device registry, per-TV credentials, signing
  key, and Telegram CI. Update in place.


## v0.1.3.1 — Compact remote settings
- Keep the remote screen free of the long management button list; the active
  TV name opens the device picker (including Add device).
- Open Settings with the gear beside play/pause. Connection check, selected-TV
  management, ongoing activity and DBG remain available. Rename, change IP,
  re-pair and forget are grouped under Manage device; forget still asks for
  confirmation.
- Preserve the existing D-pad, remote keys, optional volume, saved credentials,
  foreground network policy and persistent APK signing. Menus are local and
  do not initiate network work until an explicit connection action is chosen.


## v0.1.4 — Circular navigation, rotary controls and app cards
- Draw the disc in a lightweight native Canvas view, with accessible virtual
  buttons for eight sectors plus OK. Tap/release sends exactly one key; drags
  and canceled gestures do not send a direction.
- Cross of five in-app cards: Remote at center; Media (swipe right), Apps
  (left), My devices (down), Settings (up). Start well inside the round display;
  no system gesture-exclusion rectangles. Secondary cards keep vertical lists
  scrollable and return via their heading or horizontal interior swipe.
- Consume SOURCE_ROTARY_ENCODER ACTION_SCROLL only on Remote and Media.
  Integrate fractional steps, bound pending volume to four signed detents,
  discard stale steps after 900 ms and cancel on screen-off/failure. Check
  advertised volume support, provide reverse-crown setting. No timed polling.
- Fire TV Lightning GET /v1/FireTV/appsV2 (appId/name; filter launcher tiles
  and not-installed records), POST /v1/FireTV/app/{package}. Catalog fetched
  on demand with a 512 KiB response bound, up to 256 valid results, no icon
  downloads or persistent catalog. Source: hms-homelab/hms-firetv,
  src/services/AppSyncService.cpp and README (MIT).
- Google TV Remote v2 feature 512 and protobuf field 90 app_link. ID maps to
  market://launch?id=..., explicit publisher links preferred if firmware/Play
  Store opens a store instead. No installed-app enumeration in Remote v2.
  Source: tronikos/androidtvremote2, remotemessage.proto and androidtv_remote.py.
- Store up to 12 explicit favorites per device, preserve when re-pairing the
  same target, remove when forgetting a device. Presets are optional, not
  verified-installed apps; no automatic launch or replay on transport errors.
- Preserve v0.1.3.1 TLS, idle release, ongoing activity, signing and Telegram CI.
- Hardware acceptance: test touch sectors and system edge swipe, diagonal
  drag cancellation, both rotary directions/rate while playing, app catalog
  and launch on Fire TV, packet delivery and actual launch on TCL Google TV.
- Future optional first-party Relay URI (relay://open) for reliable direct
  launch when Google TV resolves the app's custom deep link.


## v0.1.4.1 — Tap navigation and Google TV app launching
- On Galaxy Watch7, system navigation intercepted interior horizontal swipes.
  Replace gesture interception with a local Cards sector and accessible 2x2
  picker. Keep TV Options in Media; preserve rotary volume and native Back.
- Existing Google TV package pins now use https://play.google.com/apps/launch?id=...
  with explicit resolver package com.android.vending and store-page fallback.
  Direct publisher links remain supported; add optional Netflix, YouTube and
  Prime presets. Protocol reference: sonalder-darlene/libremote-android-tv,
  PROTOCOL.md (app link fields 1-4); Home Assistant Android TV Remote
  integration (publisher links).
- Report explicit remote rejection codes in DBG, with a bounded 650 ms
  observation for launches only; a write without an error does not prove the
  app opened. No new TV-side component or automatic replay.
- Hardware acceptance: tap Cards and all four pages; confirm system swipes
  remain native; try a publisher link first, then an existing Relay package
  pin on TCL with Projectivy. Firmware compatibility not assumed.
- Keep signing key, saved devices, pins, pairing and network policy unchanged.


## v0.1.4.2 — Customizable three-way gestures
- Real Watch7 testing clarified that only right-to-left conflicts with native
  Back. Restore rightward, upward and downward interior swipes on Remote.
- Preserve the local Cards sector and secondary-page title taps. Restore a
  rightward swipe to Remote on secondary pages with its own assignment;
  leave vertical scrolling and right-to-left untouched.
- Settings > Gestures: persistent global enable and independent destinations
  (any card or Disabled). Defaults match the working v0.1.4 gestures.
  No system gesture exclusion, Bluetooth, new network activity or signing changes.
- Hardware acceptance: test a swipe in each direction and from the edge,
  remap an enabled swipe to Apps, disable one, disable all, restart and verify
  settings persist; verify vertical list scrolling and rotary volume.


## v0.1.5 — Corrected gestures and optional Relay launch bridge
- Hardware clarified that left-to-right is the native Back swipe. Reserve
  that direction; restore right-to-left, keep both vertical bindings on Remote,
  and preserve previous horizontal assignments under the corrected direction.
- Direct Netflix and YouTube links succeeded on TCL, while both Play-based
  package routes failed even without Projectivy. Add additional known publisher
  links and a versioned Relay link protocol, without claims of universal support.
- Optional per-Google-TV IDs via Relay routes existing package pins to the
  allowlisted activity on Relay 0.1.25+; direct links stay direct. No package
  resolver for custom relay:// links and no automatic retry/fallback.
- Relay local settings control authorization; no remote enumeration or
  persistent listener. Keep Fire TV launch, pairing, keys, signing and CI.


## v0.1.6 — Native Relay playback card
- Relay 0.1.26 provides a separate private-LAN TLS playback endpoint during
  explicit pairing or an active player. Visual fingerprint comparison and
  six-digit PIN; encrypted per-TV watch credentials, token hash on Relay.
- Cards → Relay playback; can also be mapped to any supported gesture.
  Display speed-adjusted remaining, now/estimated finish, progress,
  play/pause and available Matroska simple chapter markers; only seek to
  actual markers in the same session, no arbitrary command.
- Poll every 12 seconds only when the activity is resumed, screen
  interactive and this card visible; interpolate between replies, stop
  on failure. Native Ongoing estimate from last snapshot, no background
  polling. Stale/unknown values labelled, actual finish not guaranteed.
- No video name, account data, extra range requests or new permissions.
  No MP4, nested/ordered or unread-only chapter metadata yet.
- Hardware acceptance: pair visually on TCL then Fire TV, compare Relay
  overlay with watch playback, pause/resume, test MKV chapter seek, screen
  off/on, switch TV, revoke pairing, confirm TLS failure if identity changes.
  Preserve existing launch links, keys, Wi-Fi policy and signing.

## v0.1.7 — Expiring Ongoing session
- Native notification timeout, default 15 minutes after the last remote use
  (1/5/10/15/30/60 configurable). A playing Relay snapshot uses the estimated
  finish plus five minutes, capped at 24 hours per snapshot. Paused, unknown,
  failed or ended playback falls back to the last interaction's idle deadline.
- Closing a finishing Activity or End session cancels the notification;
  End session does not disable the feature permanently. Real use starts a
  new session. OS process termination need not deliver a lifecycle callback,
  so the native timeout remains the safety net.
- No service, alarm, additional Wi-Fi requests, polling or wakelocks.

## 0.1.9 through 0.1.11
- System language resources, first-input latency statistics and explicit
  recovery from Google TV startup TLS failures. Validate timings on hardware.
- Fire TV BLE gamepad beta isolated from Wi-Fi. Test native discovery,
  host approval, reconnection after sleep and return to Wi-Fi.
- Build debug and R8 release candidates in CI. Publish only by manual
  approval of the exact candidate from main.

## 0.1.12 — Wi-Fi only
- Retire the Fire TV BLE beta after unreliable discovery in the native
  controller picker. Remove Bluetooth permissions and setup from the app.
- Keep existing Wi-Fi and Relay pairings and the reviewed release workflow.

## 0.1.13 to 0.1.16 — Watch UI
- 0.1.13 — OLED dial, vector icons, key feedback and optional send times.
- 0.1.14 — Grouped settings, TV ordering and a local Relay time estimate.
- 0.1.15 — Editable favorites grid, local badges and accent color selection.
- 0.1.16 — Circular playback progress, compact times and separate Relay settings.
- Verify tap and swipe accuracy, text fit, session recovery and real playback on the watch before publication.
