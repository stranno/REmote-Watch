# Pairing from the watch · 0.1.2.5-bt

## Why a generic BLE scan can work when Add accessory does not

The [Android TV 12 accessory scanner](https://android.googlesource.com/platform/packages/apps/TvSettings/+/refs/tags/android-12.0.0_r1/Settings/src/com/android/tv/settings/util/bluetooth/BluetoothScanner.java)
uses adapter discovery and rejects results without a name. The
[input filter](https://android.googlesource.com/platform/packages/apps/TvSettings/+/refs/tags/android-12.0.0_r1/Settings/src/com/android/tv/settings/accessories/InputDeviceCriteria.java)
requires peripheral class and a matching minor class. In
[btm_ble_update_inq_result](https://android.googlesource.com/platform/system/bt/+/refs/tags/android-12.0.0_r1/stack/btm/btm_ble_gap.cc#1630),
GAP Appearance 0x03C4 maps to gamepad. Without Appearance, a complete
16-bit service list containing 0x1812 yields peripheral with minor class
zero. That fails the input filter. The public
[advertising builder](https://developer.android.com/reference/android/bluetooth/le/AdvertiseData.Builder)
does not expose AD type 0x19. Service data with UUID 0x2A01 would be a
different field. These are AOSP findings. TCL may customize discovery.

## Check feasibility without removing a bond

Keep the TV's Add accessory screen open and select Bluetooth LE → Find TV via
BLE on the watch. The 12-second foreground scan works with a linked host too.
Saved means an exact match to an approved bonded address seen over the air.
Check the suffix against Choose paired BLE host. A broadcast-only result
cannot be used for pairing. A negative result is inconclusive while linked.
For a second scan use Disconnect host (keeps the bond) if needed. Addresses
can rotate. Names alone cannot establish identity. The scan does not infer a
TV from signal strength. DBG logs counts and saved address suffixes.

## New TV only

With no active host, choose Pair another BLE host, then Find TV via BLE.
Only select a connectable device you can identify. Check the address and
confirm Pair. Accept matching system prompts on both screens. If the TV
connects as a HID host, select Approve bonded host and verify launcher input.
No TV app is involved. Discovery does not automatically pair or approve.

The TV must advertise connectably and accept pairing initiated by the watch.
A TV searching for accessories might only scan. Roles are reversed compared
to the TV probe. Android chooses the transport with createBond() on API 36,
so dual-mode devices can still pair for audio. An accepted bond alone does
not prove HID discovery or subscription. No changes to Wi-Fi or the stored
approval, encryption and notification requirements.

## Direct LE test · 0.1.2.6-bt

From setup or Experimental Bluetooth, select Direct LE test before entering
BLE HID. Leave the TV on its launcher. Select your paired TV and verify its
address, or enter its full public Bluetooth address (not the Wi-Fi address).
This does not require the TV app. Keep the dialog open for up to 30 seconds.

The watch checks for an existing GATT link, then requests a direct connection
with TRANSPORT_LE. Android still needs a connectable advertisement from the
TV. No scan list, HID advertising, service discovery or bond request is
started by this test. Only this test's client is closed on exit.

A connection confirms LE reachability in the current bond state. Android
can share links, so it does not establish who initiated the radio link,
whether a new TV will pair, or whether the TV will subscribe to HID.
An existing link makes the result inconclusive. A timeout or nonzero status
alone does not identify the cause. Keep existing bonds intact.

## Watch7 and TCL firmware findings

Scope: SM-L315F, L315FXXS3BZF4, API 36 and TCL V8-008T01-LF1V548.002110.
The goal is first pairing from Add accessory with a regular watch app.
The initial TV-side BLE scan and Pair already worked. The user verified HID
navigation and reconnection after restarting both devices.

### What the TV checks

In the supplied TvSettings APK, BluetoothDevicePairer registers
InputDeviceCriteria. The input class test requires a major class of 0x0500
and a nonzero result from deviceClass & 0x00CC. The separate A2DP criteria
require major class 0x0400. The TV's bonded-device dump showed these values:

| Device | Class | Input class test |
| --- | --- | --- |
| Watch BLE, cached HID UUID 0x1812 | 0x0500 | Fail |
| Watch dual-mode | 0x0704 | Fail |
| Gamepad (reference) | 0x0508 | Pass |
| Keyboard (reference) | 0x0540 | Pass |

These are cached observations and reference calculations. No trace in the
supplied logs establishes the exact class of the first unbonded discovery.
AOSP's mapping above explains the observed BLE class. Passing the class
test alone would not guarantee pairing.

### Why changing the watch report map does not address discovery

* BleHidBackend already requests discoverable, connectable advertising
  on this watch and includes the HID service UUID. The TV evaluates the
  class before it can read the GATT report map.
* The watch's AdvertiseManager uses AdvertiseHelper.advertiseDataToBytes
  for advertising data and scan responses. The hidden setIncludeAppearance
  is boolean. When enabled the helper writes the fixed field 03 19 C0 00
  (generic watch). A gamepad field would be 03 19 C4 03. The current app
  doesn't enable that option. These bytes come from static analysis.
* TransportDiscoveryData serializes a type byte and zero or more blocks,
  each at least three bytes (TransportBlock.totalBytes). It cannot represent
  the required three-byte type-plus-value field with valid blocks.
* AdvertiseBinder checks BLUETOOTH_PRIVILEGED for directed advertising.
  A direct GATT client request is a separate operation. It timed out both
  on the launcher and during Add accessory. This does not prove that the TV
  can never advertise.
* TCL AutoPair filters manufacturer data and requires a name containing
  _RC on this firmware. Its exclude_paired_device setting can lead to
  removing an existing remote bond. Keep the physical remote paired.

Revisit if a public API allows selecting GAP Appearance or a TV update
accepts generic HID peripherals. Verify discovery on an unpaired test TV
before changing the working bond. Verify encrypted HID input separately.
