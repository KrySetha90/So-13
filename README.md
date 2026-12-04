# FPS Layer 1.5 (source)

Open in **Android Studio** (Koala+), let Gradle sync, **Build > Build APK(s)**.
Or push to GitHub: `.github/workflows/build.yml` builds `app-debug.apk` for you (Actions tab).

Everything from FPS Layer 1.4 is kept:
- Status panel, overlay + notification permission buttons
- Measurement mode: Auto / Record + FPS layer / Screen capture (no ADB) / SurfaceFlinger layer (ADB)
- Overlay appearance: update interval, text size, opacity, FPS graph, colour by FPS, lock position (touch-through)
- Overlay stats: RAM, battery, power draw (W), temperature + heat level
- Start / Stop overlay, ADB setup text + Copy ADB command
- Quick Settings tiles: FPS Record, FPS Capture
- About

New in 1.5:
- Quality 720p / 1080p / 1440p, forced recording FPS 30 / 60 / 120 (output re-drawn at a fixed rate)
- Two record buttons: mic OFF and mic ON
- Saves to /storage/emulated/0/Download/Screen_record_Fazk.me/ (auto-created)
- Glass UI, "Contact me" pill + small round Telegram icon (also on the overlay) -> https://t.me/heloimal
