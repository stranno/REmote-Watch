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
