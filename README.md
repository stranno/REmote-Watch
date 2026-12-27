# REmote Watch

A standalone, local-network Wear OS remote for television and playback devices.

**v0.1.0 — Fire TV proof of concept.** Enter the IP of an awake Fire TV,
approve its certificate, and pair with the TV's on-screen PIN. Basic navigation
and play/pause are supported; volume appears when advertised by the device.
No phone companion, developer settings on the TV, ADB control, or cloud.

See [roadmap, security notes and hardware test plan](docs/ROADMAP.md).

Build with JDK 17, Android SDK 36 and Gradle 8.13:

```sh
gradle :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions also builds and uploads the debug APK on pushes and pull requests.
The optional repository secrets `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID`
enable build-result notifications. The debug artifact is for testing: the runner's
debug signing key may differ between runs. Configure a persistent key before
distributing updates.

Fire TV protocol reference: [Firehose Remote](https://github.com/AustrianCanvasSociety/firehose-remote)
and [its protocol documentation](https://github.com/AustrianCanvasSociety/firehose-remote/blob/main/docs/protocol.md).
This is an independent, unaffiliated project, not a fork. Fire TV and Google TV
are third-party products.
