# Cast

Android app for casting local video files or direct video URLs to compatible LG Smart TVs on the same Wi-Fi network using DLNA/UPnP, with an experimental screen-mirroring mode.

## Video casting
1. Connect your phone and TV to the same Wi-Fi network.
2. Open Cast and tap **Scan TVs**.
3. Select the TV.
4. Paste a direct video URL or choose a video from the phone.
5. Tap **CAST TO TV** and use the Play/Pause/Stop controls.

## Screen mirroring
1. Connect the phone and TV to the same Wi-Fi network.
2. Tap **SCREEN MIRROR** and approve Android's screen-capture prompt.
3. Open the TV's web browser and enter the local address shown by the app (it ends in `:8766/tv`).
4. Tap **STOP MIRRORING** on the phone when finished.

Screen mirroring streams the phone display as a low-latency MJPEG feed over the local network. It requires a TV browser that can display an MJPEG stream; it does not use Miracast or guarantee automatic TV-browser launch. Protected content and some apps may show a blank screen because Android blocks capture. The current mirroring stream sends video frames only, not phone audio.

## Build
- Android SDK 35
- JDK 17
- Android Gradle Plugin 8.7.3 / Gradle 8.9
- Codemagic workflow included in `codemagic.yaml`

Built by Favour.
