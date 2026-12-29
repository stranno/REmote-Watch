# Audio-first Bluetooth experiment (0.1.2.2-bt)

The experimental package is now io.github.remotewatch.bluetooth and uses the
same signing configuration as main. Install it alongside the production watch
app; its app preferences are independent. Bluetooth system bonds remain shared.
On a TV the existing probe can still be used; the new probe component is
io.github.remotewatch.bluetooth/io.github.remotewatch.BluetoothProbeActivity.

1. In REmote Watch BT enter Audio-first test. Our Classic HID and BLE GATT
   endpoints are shut down before opening the test.
2. Use Native Bluetooth settings, Make watch visible (120 s), or Scan hosts &
   pair. Pair only the chosen TV through the normal system confirmation. A TV
   might appear as an audio receiver; the app does not force any audio route.
3. Choose paired TV. Refresh audio / bond, optionally Read TV service UUIDs.
   A2DP state refers to the watch's public source proxy, and the UUIDs are
   cached/asynchronous evidence, not proof of actual profile negotiation.
4. Try Media remote HID (consumer-only, SDP Remote Control subclass), Standard
   HID, or BLE HID. Explicitly connect/approve the SAME paired TV in its HID UI.
   Check Play/Pause, volume, D-pad and reconnection. No report acceptance is
   treated as a TV acknowledgement.
5. For comparison, try the Media remote profile without an audio-first bond.
   Test TCL and Fire TV independently. Do not remove the companion phone bond
   or automatically delete any system bonds; if a TV caches an obsolete
   descriptor, manually remove only that TV's bond on both ends.
6. If the TV sends audio to the watch or enters an unwanted playback screen,
   disable the connection's Audio switch or disconnect the TV in system
   settings; the app intentionally does not manipulate routing.

Normal Android apps cannot change global Class of Device or enable A2DP Sink /
AVRCP Controller on demand. This is native audio-assisted pairing followed by
HID, not emulation of earbuds, AVRCP or LE Audio. A shared system bond does not
guarantee that the TV will open a HID service. The new descriptor has no
keyboard or mouse collections and only Consumer usages; host key mapping
varies. No new privileges, hidden APIs, root, audio playback, background
services or automatic pairing. DBG records anonymous profile/UUID flags,
bond and selected ACL/A2DP events while the screen is active. It cannot
observe all system events while the settings UI covers the experiment.

On the watch:
```powershell
adb -s WATCH_SERIAL logcat -d -v threadtime -s "REmoteWatch:I" "*:S" | Out-File -Encoding utf8 D:\remotewatch-audio-dbg.txt
```
