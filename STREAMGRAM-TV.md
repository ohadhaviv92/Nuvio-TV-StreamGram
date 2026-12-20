# Nuvio StreamGram TV

Public GPL-3.0 fork of [NuvioTV](https://github.com/NuvioMedia/NuvioTV), based on `dev`.

Repository: https://github.com/StreamGram-Apps/Nuvio-TV-StreamGram

## Install and set up

Install the APK matching your TV: `arm64-v8a` (64-bit ARM), `armeabi-v7a` (32-bit ARM), or `x86_64` (Intel/emulator). Android 7.0 / API 24 or later is required. The app identity is `com.shontimedia.nuvio.streamgram.tv`, separate from official Nuvio TV.

1. Open **Settings → Integrations → StreamGram** and select **Enable StreamGram**. First startup extracts and verifies bundled resources; allow up to a few minutes on slow devices.
2. Select **Setup with phone · QR**. Scan using your phone camera while connected to the same Wi-Fi. Keep this TV screen open. If your network isolates clients, the phone cannot connect; use a network that permits local device access.
3. Complete StreamGram setup and choose an admin password. In an unconfigured APK, supply your Telegram API ID/hash and TMDB bearer token. Keep Public URL at `http://127.0.0.1:8770` for playback on this TV.
4. Select **Connect Telegram · QR** on the TV. In Telegram on your phone, open **Settings → Devices → Link Desktop Device**. Alternatively, select **Connect Telegram · phone/code**, enter your number, request the code, and enter the code delivered by Telegram. Enter your Telegram two-step password when requested.
5. Select an account if you connect more than one. Its addon is added automatically. Search and play through Nuvio's normal interface.

The setup QR and Telegram QR are different: one opens the local setup website; the other signs Telegram into this TV. After a runtime restart, use **Unlock with admin password** before another Telegram login if the setup session is no longer available.

## Runtime and privacy

StreamGram and Node are embedded in the APK. Users do not install Node, Docker, or a separate server. The portable server and Android runtime are pinned by URL and SHA-256 in `streamgram/tv-versions.json`. Existing portable dependency implementations are retained.

Node runs once per disposable `:streamgram` service process. Disabling StreamGram, leaving the app while no supported external playback service is active, or selecting restart releases that process. Returning to the enabled app starts it again. A process failure is displayed and requires an explicit restart; it does not trigger an endless restart loop. Force-stop terminates the service. Android can reclaim background processes.

The server listens on loopback port 8770. A private, authenticated TV bridge uses loopback port 8771. Phone setup temporarily opens port 8772 on the local network and requires the pairing QR/link. It expires after ten minutes and closes when leaving the StreamGram activity, closing setup, disabling, or restarting. Existing StreamGram admin authentication and same-origin checks remain in force. Local setup uses HTTP; use a trusted local network.

Configuration, Telegram sessions, and the selected account live in Android's private app storage. Updates signed with the same key preserve them; uninstalling or clearing app data deletes them. Automatic Android backup is disabled. Runtime addon entries are excluded from persisted addon preferences and cloud addon/catalog sync. Saved-library sync strips local StreamGram source and artwork URLs while preserving the favorite’s metadata. Private loopback paths are redacted from Android HTTP/player logs; raw Node output is discarded.

## Credential variants

- Default: credentials are not bundled, even when credential environment variables or a local credentials file exist.
- Configured: explicit opt-in bundles Telegram API ID/hash and the TMDB bearer token. These values are extractable from the APK. Configured asset names end in `-configured.apk`.

Both variants share one app and signing identity. Users may deliberately install either variant. Automatic update selection preserves the credential variant and CPU architecture and reads releases only from this fork.

## Local builds

Requirements: JDK 17, Python 3.12+, Node 22+ for gateway tests, Android SDK 36, NDK `29.0.14206865`, CMake `3.22.1`, and upstream native dependencies.

Create private signing material and an ignored `local.properties`:

```sh
python3 scripts/configure-streamgram-tv.py
# Adjust sdk.dir in local.properties for your Android SDK.
python3 scripts/prepare-streamgram-tv.py
python3 native/usenet/scripts/fetch_prebuilts.py
node --test scripts/test-tv-gateway.cjs
python3 scripts/test-streamgram-tv.py
python3 scripts/smoke-streamgram-tv.py
./gradlew :app:testFullReleaseUnitTest --tests 'com.nuvio.tv.streamgram.*' --tests 'com.nuvio.tv.updater.*' :app:assembleFullRelease
python3 scripts/package-streamgram-tv.py
```

The signing helper reuses `~/.config/nuvio-streamgram-tv-signing/release.jks` and `signing.json`. **Back up that entire directory privately**: losing it prevents updates to existing installations. Neither file belongs in Git. Optional `--properties /private/client.properties` copies allowlisted Nuvio backend and integration client settings. `--github` configures build/signing secrets on this fork without logging their values.

For a configured local build, copy `streamgram.env.example` to ignored `streamgram.env.local`, fill in the three credential values, and set `STREAMGRAM_BUNDLE_CREDENTIALS=1` for **preparation, Gradle, and packaging**. Reprepare whenever changing variants. Telegram account session data is never a build input.

Preparation downloads only checksum-verified archives. All runtime files, licenses, dependency inventory, and checksums are packaged as assets; no dependencies are downloaded at app runtime. Output APKs and build metadata are collected under `build/streamgram-tv/dist`.

## GitHub Actions and releases

Open **Actions → Build Nuvio StreamGram TV → Run workflow** on `dev`.

- **artifact** (default): build signed APKs and run the emulator smoke test. Creates no tag or release. APK artifacts expire after 14 days.
- **draft**: after successful build and smoke checks, upload APKs to a draft release.
- **publish**: after successful build and smoke checks, publish a release.
- **Bundle credentials**: explicitly select a configured build using repository secrets.

Required signing secrets: `NUVIO_RELEASE_KEYSTORE_BASE64`, `NUVIO_RELEASE_KEY_ALIAS`, `NUVIO_RELEASE_STORE_PASSWORD`, and `NUVIO_RELEASE_KEY_PASSWORD`.

Optional app client configuration: `NUVIO_TV_LOCAL_PROPERTIES_BASE64`.

Configured builds require `STREAMGRAM_TELEGRAM_API_ID`, `STREAMGRAM_TELEGRAM_API_HASH`, and `STREAMGRAM_TMDB_BEARER_TOKEN`.

Update `versionName` and increase `versionCode` in `app/build.gradle.kts` for each new app version. Release tags use `streamgram-tv-v<VERSION_NAME>`. Hyphenated versions are prereleases. Existing tags must resolve to the exact build commit. A rerun may replace assets for the same source and release visibility; it never moves a tag or silently publishes a draft. Configured and unconfigured assets may coexist on the same matching-source release.

Each build includes per-variant SHA-256 sums and provenance with source commit, app version/code, runtime pins, ABIs, and signing certificate fingerprint. Release jobs depend on successful build and Android smoke jobs.

## Validation limits

Automated tests cover credential opt-in and omission, environment clearing, bridge authorization, pairing and revocation, LAN/origin boundaries, manifest URL policy, log redaction, release version parsing and asset selection, packaged resource hashes, signatures, and Android runtime start/restart with private data persistence.

Before describing a release as fully tested, verify on an actual TV: remote focus/navigation; phone setup on the same Wi-Fi; real Telegram login through QR, phone/code, and two-step password; search/playback and seeking; account switching; disable/re-enable; external playback lifecycle; and installing a newer APK without losing sessions. Emulator checks do not establish those results.

## Upstream maintenance

Keep `origin` on this fork and `upstream` on NuvioMedia/NuvioTV. Merge upstream `dev` while retaining app identity, signing, StreamGram lifecycle, credential policy, updater source, and release workflow. Preserve GPL notices and the pinned source/runtime provenance; rerun validation after upgrades.

### Local verification — 20 December 2026

Signed release APKs for ARM64, ARMv7, and x86_64 passed resource-integrity, credential-omission, certificate, and native-alignment checks. The release APK passed the Android 35 ARM64 emulator test for embedded server startup, restart, and private-file persistence. The TV settings and phone-setup QR were also inspected on that emulator. Targeted Kotlin tests, four credential-policy tests, three gateway tests, and the bundled setup/admin handoff smoke passed locally.

This verification used an unconfigured build and no real Telegram account. Real login, playback, seeking, and physical-TV compatibility remain manual checks.
