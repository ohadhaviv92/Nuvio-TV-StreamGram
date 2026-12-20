# Nuvio StreamGram TV

Android TV fork with bundled StreamGram, Telegram login on the TV, and phone setup through a temporary local QR link.

- [Setup, builds, signing and release instructions](STREAMGRAM-TV.md)
- [Build test APKs or create a release](https://github.com/StreamGram-Apps/Nuvio-TV-StreamGram/actions/workflows/android-release.yml)
- [Releases](https://github.com/StreamGram-Apps/Nuvio-TV-StreamGram/releases)

Based on NuvioMedia/NuvioTV `dev`. Original upstream documentation follows.

---

<div align="center">

  <img src="assets/brand/app_logo_wordmark.png" alt="Nuvio" width="300" />

  <p>
    A free, open-source media app for your phone, your desktop, and the TV you already own.
    <br />
    Bring your own sources. Nuvio turns them into a library with artwork, ratings, subtitles, and your place saved on every screen.
  </p>

  [Website](https://nuvio.tv) · [GitHub releases](https://github.com/NuvioMedia/NuvioTV/releases/latest) · [Support Nuvio](https://nuvio.tv/support)

</div>

## Get Nuvio TV

- [Android TV on Google Play](https://play.google.com/store/apps/details?id=com.nuvio.app)
- [Android TV APK](https://github.com/NuvioMedia/NuvioTV/releases/latest)

## Build from source

```bash
git clone https://github.com/NuvioMedia/NuvioTV.git
cd NuvioTV
./gradlew :app:assembleFullDebug
```

Nuvio TV is built with Kotlin, Jetpack Compose, TV Material 3, and Media3. Development requires Android Studio, a JDK, and the Android SDK.

## License

[GNU General Public License v3.0](./LICENSE)
