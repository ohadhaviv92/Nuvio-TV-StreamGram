# StreamGram startup, ordering and upstream update protection

## Goal

Let users open Home while Telegram connects or wait briefly for StreamGram to be ready. Give them one switch to remember both the embedded add-on’s position and the positions of its catalog rows on Home.

## Settings

Show these two switches in **Settings → Integrations → StreamGram** as soon as the user enables StreamGram, even while it is starting or offline. Both default to **On** for new users.

| Switch | On | Off |
| --- | --- | --- |
| **Wait for Telegram at startup** | Wait up to 10 seconds for Telegram to connect and the embedded add-on to load. | Open Home without waiting for StreamGram. Continue connecting in the background. |
| **Remember catalog and add-on order** | Save and restore the positions users choose in both reorder screens. | Append StreamGram to the installed add-ons and use the default order for its catalog rows. Ignore saved StreamGram positions and stop recording new ones. |

The switches work independently. For example, a user can skip the startup wait and still have StreamGram return to its saved position when it becomes available.

## Implementation plan

### 1. Store the preferences

- Persist two device-wide booleans, `wait_for_connection` and `remember_order`. Read them before the startup decision. Keep saved positions local to the profile that owns the add-on list.
- Hide the switches when StreamGram is disabled. Keep their values for the next time it is enabled.
- For apps that previously had separate ordering switches, use the combined value if present. Otherwise, default each missing old value to true and set `remember_order = remember_catalog_order && remember_addon_position`. This preserves either previous opt-out.
- Add localized labels and verify that both switches are reachable with a TV remote without obscuring phone setup.

### 2. Bound the startup wait

- Start StreamGram through the existing service lifecycle whenever the integration is enabled. The wait switch controls when the startup screen can close.
- On cold launch, skip the wait if the switch is off, the server is paused, setup is incomplete, or no usable Telegram account is selected.
- When waiting, track Telegram connection and successful add-on manifest loading independently. Continue to Home as soon as both are ready, in either order.
- Keep waiting during temporary Telegram retry delays. Release the startup screen immediately on terminal failure or if user action is required. Enforce a single 10-second deadline measured from app launch. Switching profiles or resuming with a running service keeps the original deadline. If idle shutdown stopped the service, give the new server its own readiness check and deadline.
- After the deadline, allow background connection and manifest loading to finish. Refresh Home when the add-on arrives without requiring a relaunch.

On the beta branch, MainActivity starts the service during creation. The server caches compiled Node modules in the app’s private code cache and flushes them after the first connection attempt settles. The cache is optional.

Playback requests that take a single snapshot of installed add-ons share a 15-second deadline from launch or idle restart. This includes time already spent on the startup screen. Skipping the splash wait still opens Home immediately. If playback starts during setup, the request waits for Telegram and the local manifest before reading the list. This can delay other add-ons in that request. Missing accounts, terminal failures and the deadline release playback. Native media server requests bypass this wait.

### 3. Save and restore both orders

- Use a stable identifier for the embedded add-on and stable catalog keys based on that identifier, content type, and catalog ID. Keep a separately installed StreamGram add-on distinct. Never store account URLs or tokens as ordering keys.
- Use the existing reorder screens. On save, record the add-on’s index and each catalog row’s place among all Home rows. Persist moves even when the relative order of ordinary add-ons is unchanged.
- Restore positions when StreamGram becomes available, including after Home opens. Clamp out-of-range positions, avoid duplicates, and preserve the relative order of other items.
- Keep embedded positions out of cloud sync. When applying a remote reorder, merge the local positions back in only if remembering is enabled.
- Apply changes to the ordering switch immediately. When off, exclude only embedded StreamGram positions from ordering reads and writes. Preserve other add-ons, catalog visibility, custom titles, and account settings.

### 4. Keep the integration working across upstream releases

A clean Git merge can still leave a working settings screen connected to nothing. Check the code that reads each preference and the host app behavior it controls. Apply the same checks to every release channel.

#### Map the integration before porting

Keep StreamGram logic in a dedicated module. Limit changes in upstream-owned files to the calls needed to connect the module to the host app. Use this table to identify the equivalent files in the target repository.

| Area | What the fork owns | What the host app must still do |
| --- | --- | --- |
| Startup | Deadline and readiness state | Start the timer at cold launch, observe it in the splash screen, and report add-on success or failure |
| Settings | Switches, migration, status, phone setup | Register the settings screen and load preferences before deciding whether to wait |
| Add-ons | Stable embedded ID and position helpers | Observe the manifest, insert the add-on once, and honor the switch on reads and writes |
| Home and sync | Local row identifiers and ordering policy | Filter saved positions when disabled, merge local rows after sync, and exclude private URLs from uploads |
| Playback | Service ownership and idle shutdown | Keep the runtime alive while an external player owns it and release it on return |
| Runtime | Embedded server, bridge, native entry point and setup gateway | Register the service, attach native libraries, package the runtime and report connection state |
| Distribution | Version pins, update selection, validation and build workflows | Preserve app identity, signing continuity, the fork’s update source and the correct APK variant |

#### Protect both update paths

1. Track upstream tags and exact commits. Prepare each candidate in a temporary Git worktree. Stop on unexpected conflicts or changed upstream pins.
2. For the current development line, merge the new upstream release into the fork. For an older Stable line, start from its last integrated tag or apply a version-specific bootstrap patch to its pinned base. Restore the fork-owned module, resources, tests and workflows. Port the calls inside shared host files separately.
3. Maintain a versioned integration manifest listing required files and calls. Accept equivalent implementations where upstream versions differ. Read these requirements from the trusted pre-merge revision so an update cannot silently weaken its own checks.
4. Before pushing, inspect the exact candidate tree. Reject missing, commented-out or disconnected calls and unexpected edits to fork-owned files. Report each affected path and missing call. On failure, discard the candidate and leave the branch, tag and release untouched.
5. After the source checks pass, push the branch and tag atomically. Build the exact verified revision. Repeat the source checks before signing, run behavioral tests, verify the APK and exercise the packaged runtime on an emulator. Publish only after all release checks pass.
6. When upstream moves a hook, review the new call site, update the relevant Stable patch and manifest, and add a regression test. Rebuild both paths. If a build fails after the push, keep the failed tag unpublished and use a new version for a source fix.

Source checks catch missing connections. Runtime tests must also cover timing, persistence and lifecycle behavior that can change even when the same calls remain in the source.

## Acceptance tests

- [ ] On a fresh install, both switches appear enabled only after StreamGram is enabled. Changes survive a restart.
- [ ] With waiting on, test both readiness sequences. Home opens after the second signal, or within 10 seconds if a signal never arrives.
- [ ] Background the app until the service stops, then reopen. Verify the first title can find StreamGram after the new connection and manifest are ready.
- [ ] With waiting off, a slow Telegram connection adds no startup delay. StreamGram appears when ready.
- [ ] A paused server, missing account, account selection prompt, or failed manifest fetch releases the startup screen promptly.
- [ ] Move StreamGram between two add-ons and place two of its catalogs in different parts of Home. Restart with waiting off and remembering on. All three positions return after a delayed connection.
- [ ] Turn remembering off. Verify default placement immediately and after restarting. Reordering ordinary items still works.
- [ ] Switch profiles, remove an adjacent add-on, and apply a remote reorder. Check for misplaced or duplicate rows and confirm that sync contains no local StreamGram identifiers or account URLs.
- [ ] If upgrading from separate switches, test all four old combinations. Only two enabled switches produce an enabled combined switch. A later explicit choice overrides the old values.

### Upstream update tests

- [ ] Rebuild the older Stable integration from its pinned source and verify the actual resulting tree. Run the same checks on the development line.
- [ ] Simulate an upstream merge that removes the startup call but leaves the settings screen intact. Verify that the remote branch and tags do not change and that no release job starts.
- [ ] Remove the splash observer, manifest callback and both preference readers in a disposable checkout. Confirm that the report identifies each broken file.
- [ ] Verify that a compatible update preserves unrelated upstream changes, uses the intended update source and passes the same checks on a retry.
- [ ] Keep the runtime running after closing the app while the external playback service holds it. Stop the service and confirm that idle shutdown still works.
- [ ] Make a release check fail in a test environment. Confirm that no public release is created.
