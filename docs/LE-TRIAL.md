# TCL · LE-first trial (0.1.2.3-bt)

Use the experimental build on both devices. The TV probe is a temporary
setup and diagnostic tool. It never writes the HID CCC or injects keys.

1. Keep current bonds initially. Close native pairing settings and the audio
   trial. On the watch, open Bluetooth LE. For an existing TCL select Choose
   paired BLE host. If Fire TV is selected, Disconnect host first and use
   Pair another BLE host for new discovery. Keep the watch screen open.
2. On the TV open REmote Bluetooth Probe, BLE scan, select the watch marked
   HID and choose LE test. Check the device before confirming. The Bonded
   list alone cannot identify a live connectable advertisement. If the watch
   already has a link and stopped advertising, try the controls first. To
   advertise again use Disconnect host then Pair another BLE host.
3. Accept system pairing if prompted. The test uses TRANSPORT_LE and requests
   the encrypted PnP ID after discovering 1812. Android decides whether to
   start pairing. If system UI stops the probe, repeat after pairing. If no
   pairing prompt appears and there is no bond, Pair as before is still
   available. Do not recover a prior subscription for a new host.
4. Approve only the intended host on the watch. Test left/right with the
   physical remote idle, then again after LE_PROBE_RELEASED (15 seconds
   after a matching read). Exit the probe and navigate the TV launcher.
   Repeat after reopening the watch app, then test Fire TV and return to TCL.
   Do not remove the phone or Fire TV bond. A clean pairing comparison, if
   needed, involves only the matching watch/TCL bond on both sides.

## Reading the evidence

- LE_HID_FOUND means service discovery returned HID and PnP. A cached GATT
  database is possible. LE_PNP_OK is a matching value, not authentication.
  Correlate with a successful 2a50 read on the watch. That attribute requires
  encryption. A successful read alone does not mean the TV adopted HID.
- Watch reads of 2a4b (report map) and 2908 (report reference) indicate
  further enumeration. CCC ENABLED=true is a new notification request.
  CCC_RESTORED=true is historical state only. The experimental app uses
  separate preferences from the original watch package.
- HAT_INPUT or DPAD_INPUT in the foreground TV probe shows Android delivered
  input. Compare device IDs and timing with the physical remote idle.
  Actual launcher navigation after closing the probe is the end-to-end test.
- If only PnP succeeds and there is no current or saved CCC, the TV system
  has not demonstrated HID input support for this link. A normal app cannot
  force Android's HID host policy. Do not infer success from a bond alone.

Substitute the ADB serials. TV scan logs can include nearby device names
and address suffixes. Review before sharing.

```powershell
adb -s TV_SERIAL logcat -d -v threadtime -s "REmoteProbe:I" "*:S" | Out-File -Encoding utf8 D:\tcl-le.txt
adb -s WATCH_SERIAL logcat -d -v threadtime -s "REmoteWatch:I" "*:S" | Out-File -Encoding utf8 D:\watch-le.txt
```
