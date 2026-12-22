# Nuvio StreamGram TV

Public GPL-3.0 fork of [NuvioTV](https://github.com/NuvioMedia/NuvioTV), based on `dev`.

Repository: https://github.com/ohadhaviv92/Nuvio-TV-StreamGram

## Install and set up

Install the APK matching your TV: `arm64-v8a` (64-bit ARM), `armeabi-v7a` (32-bit ARM), or `x86_64` (Intel/emulator). Android 7.0 / API 24 or later is required. The app identity is `com.shontimedia.nuvio.streamgram.tv`, separate from official Nuvio TV.

1. Open **Settings → Integrations → StreamGram**. Switch on **Enable StreamGram**. Allow a few minutes for the first launch to verify and extract the bundled resources.
2. Keep this screen open and scan the QR with a phone camera on the same trusted network. If the network isolates clients, use a network that permits local device access.
3. On the phone, enter any missing Telegram API ID, Telegram API hash and TMDB bearer token. Bundled values are detected automatically. Set an admin password and select **Save & start server**. The local management service can run before credentials are available.
4. Choose **Connect Telegram** on the phone. Enter your phone number with country code, the code Telegram sends and your two-step password if prompted. The phone page also offers Telegram's own login QR for a second device.
5. Use the phone to add or switch accounts, reconnect, change preferences, or stop and restart the server. The selected account's addon is added automatically. After a stop, the phone page offers **Start server**. Switching off the TV integration shuts down both the server and pairing service and preserves saved settings.

Enabling StreamGram shows two switches on this TV. Both default to on for new installations.

- **Wait for Telegram at startup** lets the app wait up to 10 seconds for Telegram and the add-on. Turn it off to connect in the background on the next launch.
- **Remember catalog and add-on order** saves both the positions of StreamGram rows on Home and the embedded add-on’s place in the list. Turn it off to use the default catalog order and put StreamGram last. If either ordering switch was off in RC 4, the combined switch starts off.

To manage an existing connection, open the same TV panel and scan the current QR. Each code lasts ten minutes. When it expires the TV shows a new code and the phone must pair again. Leaving the panel revokes access.

## Runtime and privacy

StreamGram and Node are embedded in the APK. Users do not install Node, Docker, or a separate server. The portable server and Android runtime are pinned by URL and SHA-256 in `streamgram/tv-versions.json`. Existing portable dependency implementations are retained.

Node runs once per disposable `:streamgram` service process. Disabling StreamGram or leaving the app while no supported external playback service is active releases that process. Phone server controls start and stop the embedded HTTP server inside the process. Returning to the enabled app starts it again. A process failure is displayed and requires toggling the integration off and on; it does not trigger an endless restart loop. Force-stop terminates the service. Android can reclaim background processes.

The server listens on loopback port 8770. A private, authenticated TV bridge uses loopback port 8771. Phone setup temporarily opens port 8772 on the local network and requires the pairing QR/link. Each pairing expires after ten minutes. The listener closes when leaving the settings panel, backgrounding the app or disabling the integration. Existing StreamGram admin authentication and same-origin checks remain in force. Local setup uses HTTP; use a trusted local network.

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
node --test scripts/test-tv-gateway.cjs scripts/test-streamgram-live.cjs
python3 scripts/test-streamgram-tv.py
python3 scripts/smoke-streamgram-tv.py
./gradlew :app:testFullReleaseUnitTest --tests 'com.nuvio.tv.streamgram.*' --tests 'com.nuvio.tv.updater.*' :app:assembleFullRelease
python3 scripts/package-streamgram-tv.py
```

The signing helper reuses `~/.config/nuvio-streamgram-tv-signing/release.jks` and `signing.json`. **Back up that entire directory privately**: losing it prevents updates to existing installations. Neither file belongs in Git. Optional `--properties /private/client.properties` copies allowlisted Nuvio backend and integration client settings. `--github` configures build/signing secrets on this fork without logging their values.

For a configured local build, copy `streamgram.env.example` to ignored `streamgram.env.local`, fill in the three credential values, and set `STREAMGRAM_BUNDLE_CREDENTIALS=1` for **preparation, Gradle, and packaging**. Reprepare whenever changing variants. Telegram account session data is never a build input.

Preparation downloads only checksum-verified archives. All runtime files, licenses, dependency inventory, and checksums are packaged as assets; no dependencies are downloaded at app runtime. Output APKs and build metadata are collected under `build/streamgram-tv/dist`.

## Protecting the integration during upstream updates

The [portable implementation plan](STREAMGRAM-STARTUP-AND-ORDERING.md) maps the startup, ordering, playback and release responsibilities. The [integration manifest](streamgram/integration-manifest.json) lists the required connections in this fork. Each file lists required source fragments. A nested list allows equivalent implementations on different Nuvio versions.

The watcher reconstructs the Stable bootstrap and checks dev on every run. It prepares each update in a temporary Git worktree and verifies the candidate commit against the original fork before pushing. A missing connection or unexpected change to a fork-owned file stops the push. The release workflow repeats source verification before loading signing inputs. Android tests, packaging checks and emulator smoke tests run after the push and must pass before publication.

From a full checkout, run these checks against committed revisions with Python 3.12.

```sh
python3 scripts/streamgram_integration.py
python3 scripts/test-streamgram-integration.py
python3 scripts/test-sync-streamgram-tv.py
```

If a check fails, inspect the reported host file and port the corresponding call. Keep the older [Stable patch](streamgram/nuvio-1.1.1.patch) and the manifest in sync with intentional changes. Re-run the checks before retrying. A preview checks the source selection and the existing integrations. Only an applied update builds the proposed merge.

## Hourly release sync

**Sync Nuvio TV and StreamGram releases** runs on `dev` at minute 17 of each hour (UTC). It checks published versions, including prereleases, from `NuvioMedia/NuvioTV` and `ohadhaviv92/streamgram`. Manual runs default to preview. Clear **preview** to apply updates.

In **Settings → About → Update channel**, Stable receives releases built from two stable sources. Beta also includes previews. The watcher selects the highest semantic version of each source independently. A GitHub prerelease flag, a prerelease suffix, or an alpha, beta, RC or preview label in either release title disqualifies that pair from Stable. When both selections match, one stable release serves both channels.

The initial stable pair (Nuvio 1.1.1 and StreamGram 1.3.0) is recorded in `tvSync.stableBaseline`. The watcher waits for a new upstream release before creating the first Stable build. A TV-only RC therefore does not trigger a second build from the older pair.

When Nuvio on dev is ahead of Stable, the watcher builds Stable in an isolated Git worktree from the previous stable tag. The first such build uses the reviewed StreamGram integration patch for Nuvio 1.1.1. Shared StreamGram code, updater and workflows come from dev. Other Nuvio changes merge only into the matching source tree. Conflicts outside version fields stop the run. The stable tag records the actual source pins. The dev branch keeps its own source pins and records the last dispatched tag, global code and stable tag in `tvSync`.

Each hourly run dispatches at most one configured build, with Stable first. The next run checks publication before issuing a higher Android versionCode. An interrupted build gets one automatic retry. A new stable build also triggers a fresh beta build on the next run if a preview pair exists, so switching to Beta never requires installing a lower code.

A TV-only release candidate adds `.rc.1` to the TV prerelease number before the build metadata, as in `1.2.0-beta.9.rc.1+sg.1.3.0.build.1089`. The Nuvio and StreamGram source pins stay unchanged.

For example, `1.2.0-beta.10+sg.1.3.0.build.1090` identifies the TV revision, bundled StreamGram version and Android versionCode. The APK filename uses `.sg.` in place of `+sg.`. Clients compare the global build numbers when both are present and use TV semantic versions for older releases. A channel change only offers a newer build. It never forces a downgrade.

**Configured APKs are public.** Anyone with the APK can extract the Telegram and TMDB credentials. The workflow obtains these from GitHub Secrets. Never commit them or personal Telegram sessions.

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
