# FPS Layer 1.5 (source)

Open this folder in **Android Studio** (Koala or newer), let Gradle sync, then
**Build > Build Bundle(s) / APK(s) > Build APK(s)**. The debug APK is signed automatically:
`app/build/outputs/apk/debug/app-debug.apk`.
(No Gradle wrapper is included; Android Studio uses its own Gradle. For command line run `gradle wrapper` once.)

Features
- Quality: 720p / 1080p / 1440p (short side; aspect ratio follows your screen)
- Recording FPS forced to 30 / 60 / 120 (written into the encoder, not read from the screen)
- Sound switch (microphone)
- Saves to /storage/emulated/0/Download/Screen_record_Fazk.me/ (auto-created, MediaStore on Android 10+)
- "Contact me" glass pill + small round Telegram icon -> https://t.me/heloimal (also on the overlay)
- Frosted-glass UI (real blur on Android 12+, translucent gradient on older)
- Draggable FPS overlay layer
