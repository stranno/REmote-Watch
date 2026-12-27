# REmote Watch roadmap

## Goal
An independent, local-only Wear OS remote. Phone companion not required.
One interface, several protocol adapters. Initial hardware: Galaxy Watch7,
Amazon Fire TV Stick (including older Fire OS), Xiaomi Google TV, and Relay.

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

## v0.1.1 — Diagnostics, discovery and experimental Bluetooth HID
- DBG: rolling 80-event log, up to 80 successful command durations per transport,
  session failure counts, and on-demand PSS/Java heap measurements.
- Wi-Fi acquisition/loss/release, DIAL, TLS inspection, HTTPS, SSDP and HID stages.
  No device identifiers, addresses, tokens, PINs or server bodies in diagnostics.
- Active SSDP/DIAL discovery on the selected Wi-Fi network. Deduplicate by sender IP;
  read bounded descriptors from that same private IPv4 sender, no redirects.
  Fire TV-like descriptors rank first, other DIAL hosts are labelled; selection is
  explicit, manual IPv4 remains available, and existing pinned identity is retained.
- Classic Bluetooth HID keyboard + consumer control proof of concept via
  BluetoothHidDevice. Pairing is handled by the system; D-pad, Enter, media and
  candidate Back/Home/Menu/volume mappings. Host-dependent, not a Fire TV protocol.
- No service, periodic scanning, permanent Wi-Fi request, or input while in
  background. Existing single Wi-Fi pairing is unchanged.
- Test on Watch7: register profile, pair from Fire TV or PC, try each key,
  disconnect and return to app, note whether phone connection remains intact.
  HID report acceptance measures local stack submission, not host receipt or display.
- Next: stored multi-device list, certificate-validated IP changes, optional deep
  standby Wake-on-LAN, rotary/haptics, and refined input mapping after hardware tests.

## v0.1.1.1 — Bluetooth pairing diagnostics
- Galaxy Watch7 successfully registered HID in 8 ms; the supplied trace had no host
  connection events. The exact cause of the failed pairing is not established.
- Track the system discoverability request result, local scan mode, anonymous bond
  transitions, explicit connection attempts, foreground transitions and HID state.
- Request scan permission for visibility inspection only; no active Bluetooth scan.
- Keep the foreground screen awake for the bounded discoverability window only.
- Check current HID profile state on resume or via Check HID state. Do not pair
  or connect automatically on a broadcast.

## v0.1.1.2 — Persistent APK signing
- Dedicated PKCS#12 signing key for debug and release builds when configured.
- CI verifies the expected certificate SHA-256 before uploading an installable APK.
- Pull requests build and test without the signing key or uploadable APK.
- One final reinstall may be required to migrate from an old ephemeral debug certificate.

## v0.1.1.3 — Reverse Bluetooth discovery
- Hardware trace confirms the Watch7 enters discoverable mode for 120 s and
  connects to an already bonded Android phone; commands work. Fire TV does not
  list the watch; the precise cause is still unconfirmed.
- One explicit, foreground-only Classic inquiry, up to 20 seconds, max 32
  devices, deduplicated and filtered to non-LE-only candidates. Prioritize
  likely TV names without hiding other hosts.
- Explicit user selection and confirmation before Android system bonding.
  No automatic connection or unpairing; use Connect paired host after success.
- Log scan results by generic class/bond state and pairing transitions, not
  names or addresses. The user must make the target discoverable if possible;
  simultaneous non-discoverability cannot be solved by an inquiry.
- On Android 11 or older, request foreground location permission only when
  necessary for the system's Classic discovery API.

## v0.1.1.4 — Diagnostic isolation
- Correlate anonymous HID connection attempts, timing, profile and Activity state,
  ACL events, control request metadata and local disconnect requests. No raw
  report data or device identifiers; descriptor and reply behavior unchanged.
- Distinguish application unregistration, local disconnect requests and observed
  disconnects. The public API supplies no remote disconnect reason.
- Bounded 240-event DBG history with monotonic timestamps; latency samples remain
  bounded to 80 per transport.
- Temporary, explicit 10-minute foreground Wi-Fi debug lease, no background
  service or wake lock; normal network release policy restored on expiry.
- Compare working phone HID sessions with the Xiaomi and Fire TV; obtain system
  Bluetooth stack events if the application callbacks cannot explain rejection.

## v0.1.1.5 — HID compatibility experiments
- Preserve the original Standard descriptor; add Keyboard only (no Report ID
  in Report Protocol), Boot keyboard (Report ID 1), and Gamepad variants.
- Acknowledge valid keyboard LED output reports and use the correct neutral
  input for each profile; Gamepad releases the hat to its null state.
- One active registration at a time; explicitly disconnect before switching,
  await the system's unregister callback, and retain the user's chosen mode.
- Log the profile on connection attempts and SDP registration. Test each variant
  with the Xiaomi and Fire TV; retain the working OnePlus bond as control.
- Fresh TV bonding may be necessary if the host caches SDP; no auto-unpair.
- Public HID APIs cannot force the host to choose Boot mode or set the watch's
  global Bluetooth device class. If rejection persists, inspect HCI signalling.

## v0.1.1.6 — Bluetooth Low Energy HID feasibility
- Keep the working Classic HID and Fire TV paths; add a separate HOGP gamepad.
- Publish standard HID service UUID 0x1812, Battery and Device Information
  via a foreground GATT server; reuse the Windows-tested gamepad report map.
- Encrypted attribute access, explicit approval of a system-bonded subscribed
  host, single selected peer, bounded advertising and notification waits.
- Log service registration, advertising, link status, report-map reads, CCC
  subscription and local notification status, without peer addresses or payloads.
- Validate on Watch7, then Xiaomi / Fire TV discovery and first-time pairing.
  Public Android APIs cannot set a custom GAP Appearance or force the TV to
  accept BLE HID. This experiment is independent of the Classic descriptors.

## v0.2 — Google TV / Android TV
- Remote v2 discovery (mDNS _androidtvremote2._tcp), PIN pairing on 6467, command
  channel over TLS on 6466, protobuf framing, device identity / client certificate.
- Validate against Xiaomi Google TV, including power/volume and app-specific
  capability differences.
- No ADB, no developer options, no resident TV application.

## v0.3 — Relay integration
- Design optional first-party LAN control endpoint in Relay, authenticated by
  user-approved short-code pairing and encrypted transport.
- Player status, title, time/progress, toggle play/pause, skip +/-10 s, subtitles,
  audio track and return to library. Never expose Telegram credentials.
- No changes to Relay until the general remote is proven.

## v0.4 — Wear UX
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

## TV-side Bluetooth diagnostic (0.1.1.7)
- Sideload the signed APK on the television only; the watch can remain on 0.1.1.6.
- Launch explicitly: `adb -s TV_SERIAL shell am start -n io.github.remotewatch/.BluetoothProbeActivity`.
- With the existing watch Classic HID mode made visible, run Classic scan.
  With the watch BLE HID mode made visible, run BLE scan separately. Keep the
  watch screen awake and close the TV's native pairing screen before scanning.
- The probe reports Android discovery results without app-side class/UUID filters,
  including names, masked address suffixes, class, advertised HID UUID, cached
  UUIDs, bond state and connectability. Android itself can still filter results.
- Choose a discovered unbonded device only if desired to request system pairing;
  the probe never automatically pairs, unpairs, or forces HID host connections.
- Collect `adb -s TV_SERIAL logcat -d -v threadtime -s REmoteProbe:I "*:S"`.
  Logs contain nearby Bluetooth device names and partial addresses; review before sharing.
- No changes to the watch HID descriptors, transport, signing or CI.

## BLE reconnect experiment (0.1.1.8)
- TCL Google TV (G10/Android 12) confirmed functional BLE HID via TV-side
  pairing probe. Existing 0.1.1.6 logs had 20/20 successful key reports after
  manual host approval; opening a new session did not restore the connection.
- Store only one explicitly approved bonded host and its last known CCC value
  in app-private preferences; revalidate against OS bonds, clear on revocation.
- Restore subscription on subsequent sessions for that exact identity only.
  Still require evidence of encryption (encrypted GATT operation or API 36
  link-encryption event); fail closed if the OS does not expose it.
- Reconnect on entering the BLE screen via a bounded GATT autoConnect request
  plus connectable advertising; adopt existing callbacks/requests for the
  selected host, not arbitrary pre-existing companion-phone links.
- A previously paired TV from 0.1.1.6 has no stored approval/CCC record. Start
  with Choose paired BLE host, then approve once if it connects. If the TV
  cached subscription state and does not write CCC again, one fresh initial
  pairing may be necessary (do not blindly delete both TV Bluetooth identities).
- Verify: close/reopen app, select BLE, confirm no pairing helper or repeated
  approval needed, test keys, then repeat after TV standby. Capture
  REMEMBERED_HOST, RECONNECT_REQUEST, LINK_CONNECTED, CCC_RESTORED and
  ENCRYPTED_SEEN. If a link is established but encryption cannot be confirmed,
  the input remains blocked; this is intentional.
- Watch update only; existing 0.1.1.7 TV probe and signing configuration unchanged.

## Automatic refresh of an existing BLE link (0.1.1.9)
- In 0.1.1.8 on TCL, after swiping REmote Watch from Recents, the reopened
  server attached an existing ACL with REMEMBERED=true and CCC_RESTORED=true
  but ENCRYPTED_SEEN=false. The initial pairing had received LE_ENCRYPTION=true.
- User confirmed manual Disconnect host -> Reconnect BLE restored control without
  another pairing. Automate this sequence for the remembered host only, after
  2.5 seconds for an existing link or 6.5 seconds for another link lacking
  encryption evidence. Make at most one automatic refresh per foreground entry.
- Cancel only our selected host's connection; retain bond, approval and CCC.
  Prefer reconnect after a disconnect callback, with a bounded fallback.
  Continue to require evidence of encryption before sending reports.
- Stop pending recovery on leaving the screen, disconnecting, or forgetting
  approval. Manual Reconnect BLE also retries a selected trusted stale link.
- Verify after upgrading: leave the TV paired, start BLE, close through Recents,
  reopen and enter BLE. Look for SECURITY_REFRESH_BEGIN, SECURITY_REFRESH_RECONNECT,
  LE_ENCRYPTION=true/ENCRYPTED_GATT_TRAFFIC and BLE_REPORT PRESS_OK, without user
  intervention. If unavailable, keep the input blocked; no infinite recovery loop.

## Multi-host BLE and TV probe cleanup (0.1.1.10)
- User confirmed Fire TV also pairs and accepts BLE HID via Probe. Returning to
  the already-bonded TCL showed "waiting for HID subscription": the old
  single-host preference had overwritten the TCL's saved CCC with the Fire TV's.
- Store approval and known CCC independently for each exact bonded address;
  distinguish unknown CCC from explicitly disabled CCC. Remember the last
  connected/approved host and migrate the one legacy entry if present.
- The paired-host selector shows remembered hosts first, with transport suffixes.
  Selecting a different host switches the active app session without unbonding.
  Revoking one host or receiving BOND_NONE removes only that host's records.
- Older builds cannot reconstruct overwritten records automatically. For a
  previously verified, still-bonded host only, the user may explicitly recover
  the prior enabled subscription using "Recover prior HID subscription".
  This requires the currently selected exact bonded peer and missing CCC
  history; refuses to override an observed or stored disabled CCC. Bond,
  authorization, encryption and foreground gates remain enforced. If recovery
  fails, do a fresh pairing for that host only.
- Probe now uses short fixed-height rows with HID advertisements placed first,
  keeps full UUIDs/class in logcat, and records BLE advertising flags and raw
  GAP Appearance for further discovery investigation.
- Verify TCL -> Fire TV -> TCL without re-pairing, then close/reopen the watch
  on each last-used host. Upgrade the Probe on Fire TV only if desired;
  existing pairing utility continues to work.

## Stable reconnect window and peer diagnostics (0.1.1.11)
- With Fire TV powered off, the TCL did not produce a new successful GATT
  connection callback in the supplied isolated test. Previous mixed-host logs
  showed unselected peers reading Battery Level; identities were not logged.
- Log partial address suffixes for selected and actually connected devices,
  bond status, remembered status, GATT reads, and foreground/background changes.
  The suffix is diagnostic only; full exact bond identity remains mandatory.
- Keep one active advertising window on repeat requests for the same host,
  rather than restarting advertising or cancelling a pending connection.
  Use low-latency, high-power BLE advertisements during the bounded window;
  explicitly mark discoverable when supported by Android.
- Allow a single direct GATT connect request if a normal autoConnect request
  has not attached a host after 15 seconds. Keep advertising during the retry;
  cancel the fallback when the selected host attaches or leaves foreground.
  This is a compatibility experiment, not a way to force the TV to subscribe.
- On the watch, retain screen-on for at most 60 seconds during a pending
  connection/approval/encryption episode; stop when ready, on explicit stop,
  or on background. Repeated status events do not prolong the timer.
- Test with the Watch7 visible and no repeated button presses for one minute.
  Compare TARGET/PEER, BACKGROUND, DIRECT_FALLBACK_SCHEDULE, and GATT callbacks.
  No changes to the saved host registry, CCC handling, report map, or signing.

## Multiple Wi-Fi devices and Android TV Remote v2 (0.1.2)
- Prioritize Wi-Fi over further experimental HID investigation. Keep Classic
  and BLE backends unchanged and accessible under Experimental Bluetooth.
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
  (not render/ack times), and Bluetooth report times.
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
  Retry Add device -> Google TV. Real hardware verification pending.
