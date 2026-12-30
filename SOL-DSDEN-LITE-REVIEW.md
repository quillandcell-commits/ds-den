# HOLD — DS Den 1.2.4 and DS Den Lite 1.2.3

Hold both production releases. In the paid app, an interrupted transfer can strand imported saves or states, and an existing library writer can race the migration. In Lite, previously created ROM hacks and already active paid features can run after the paid app is removed.

## Release blockers

### 1. Blocker · Paid · An interrupted transfer can leave an empty save that every retry skips

**Files:** `LiteMigration.kt:324–379,526–548,551–565`.

`moveIn()` creates the final file before it appends and syncs the journal record. If Android kills the process in that interval, startup has no record of the empty file. Retrying finds the destination and skips it as paid data. A transferred game can appear with a missing battery save or an unreadable state even though the original is still in Lite. The same ordering affects files copied for individually picked games. Existing nonempty destinations are protected from this particular path.

**Fix:** Copy and sync under a transaction-specific temporary name. Record a durable operation that can distinguish the transaction's own published file from an existing paid file, then publish without replacement. Test process death between destination creation, journal sync, and file publication.

### 2. Blocker · Paid · A scan or another library write can race migration

**Files:** `LiteMigration.kt:180–205,274–295,481–512,599–611`, `LibraryActivity.kt:76–78,104–114,226,684–709`, `data/GameLibrary.kt:151–166`.

Start an automatic folder scan in the paid Library, open Settings from the Library, and accept a Lite import while the scan is still running. `blockIfBusy()` checks newly created screens. It does not stop the existing Library worker or its save callback. If the scan commits after migration has read the index, migration can write an older list over the scan's new entries. If the scan writes last, its own older snapshot can erase the imported entries. The ordinary index writer locks its library instance, while migration reads and replaces the file independently.

**Fix:** Have migration and ordinary writers share an exclusive commit boundary. Drain or stop active scan and emulator writes before starting the transfer, and merge against the latest paid index under the same lock.

### 3. Blocker · Paid · Failed recovery lets the player continue using saves that may be rolled back later

**Files:** `DsDenApp.kt:7–10`, `LiteMigration.kt:192–205,224–234,334–367,404–408`.

When startup recovery cannot finish, the app keeps the journal and shows a warning with an OK button. Dismissing it leaves the library and game screens usable. For example, after a storage error interrupts recovery, a player can resume an imported game and make new progress at a path still recorded as an import addition. If recovery succeeds on a later launch, it can delete that path as part of undoing the old transfer, including the player's newer save.

**Fix:** Enter recovery-only mode until rollback finishes or the transaction and its backups are safely set aside. Block library changes, gameplay that writes saves, and new imports while old journal entries can still be replayed.

### 4. Blocker · Lite · Previously unlocked games and features stay active after relock

**Files:** `Edition.kt:46–52`, `Prefs.kt:18–44`, `EmulatorActivity.kt:167–201,308–338,1091–1128`.

A ROM hack made while Lite is unlocked still launches with its patch after the player removes DS Den. The Home and Library patch actions are gated, but the emulator passes the stored patch directly to the core. In an open game, uninstalling DS Den and returning redraws lock icons while active cheats and rewind can keep running. The game's `Prefs` instance also keeps the entitlement from when it was created. This can work in the other direction: a genuine purchase can unlock the buttons while the running game still applies the locked preference values. The extra-slot overwrite dialog also commits without a fresh check if entitlement changes while it is open.

**Fix:** Enforce the patch gate before emulator boot, preserving the patched game's separate saves. Reconcile live features on return or package change, discard stale paid dialogs, and recheck when paid state operations execute. Apply fresh preferences on both unlock and relock.

## Should fix

| Applies to | Files | Problem and fix |
|---|---|---|
| **Paid** | `LiteMigration.kt:248–255,487–508,599–611` | **Importing twice adds the same play time again.** The Settings action remains available after success. Repeating it on the same Lite library adds the entire Lite total to the paid total again, even when all save files are skipped. Store the previously imported total per Lite game and source, then apply only the increase in the same transaction. |
| **Paid** | `LiteMigration.kt:481–512,530–548,627–628`, `data/NdsHeader.kt:24` | **Two ROM variants can share the migration key.** The base fingerprint uses header fields and file size. An already patched ROM imported as a regular file can share those fields with the original. Migration can send its saves and states to the other variant if the paid destination slot is empty. Confirm the ROM's actual content and patch identity for cross-app progress matching, or let the player resolve ambiguous matches. |
| **Both** | `LiteMigration.kt:47–70,128–159,415–457` | **Archive resource limits have gaps.** A large normal export can use most available storage. The importer has a free-space budget and metadata limits, but regular entries have no independent size cap, directory entries bypass the expanded-byte checks, and the raw ZIP tail is drained without a cap or central-directory validation. I found no path for an ordinary third-party app to supply that input. Bound archive size, all expanded reads, entry sizes, and concurrent export workers, then validate the finished archive before touching paid data. |
| **Paid** | `LiteMigration.kt:192–196,334–367`, `DsDenApp.kt:7–10` | **Recovery performs disk work during startup on the main thread.** A large interrupted transfer on slow storage can leave the launch screen waiting while recursive cleanup or rollback runs. Run recovery on a worker, with a recovery screen that blocks play and edits until it finishes. This was identified in source, without a measured ANR. |
| **Both** | `Edition.kt:58–82`, `LiteMigration.kt:47–54,404–419` | **The release trust rule is broader than the per-package pins.** The same-signer fallback also runs in production, and a multiple-signer package is accepted when just one signer is in the set. I found no release bypass from an ordinary debug build or unrelated signer. Require the pinned signer policy in release, check the full current signer set for multiple signers, and reserve same-signer convenience for debug if needed. An APK genuinely signed with an accepted Play or upload key still qualifies when sideloaded, as expected for the chosen certificate rule. |
| **Lite** | `Upgrade.kt:68–80,125–135`, `den/DenFamily.kt:51–55`, `LibraryActivity.kt:710–719` | **The upgrade sheet overpromises compatibility.** It says Lite plays every game even though the library explicitly reports unsupported DSi-only games. Describe supported Nintendo DS games and explain that folder-based games can require the folder to be picked again after transfer. The purchase button opens the separate paid app on Google Play, with no external checkout or hard-coded price found. Google Play's decision on the cross-app unlock was not verified. [Google Play Payments policy](https://support.google.com/googleplay/android-developer/answer/9858738) |

## Signing, provider, and release evidence

- **Identity and caller checks.** All six pins have the expected SHA-256 length. The local signed AAB upload certificates match their respective upload pins. Play-delivered certificates and the rotated-key paths on actual Android devices remain unverified. The exported provider checks Android's verified caller package and the paid signer. The importer checks the authority's owning package and the Lite signer before reading. I found no shared UID in the manifests and no direct unrelated-app read or accepted file-path traversal in the reviewed source. [Android provider caller identity](https://developer.android.com/reference/android/content/ContentProvider#getCallingPackage()) · [Android signing certificate information](https://developer.android.com/reference/android/content/pm/SigningInfo)
- **Exact release source remains a paid release condition.** The local Lite tag `v1.2.3` resolves to `349767a`. The paid code-10 source is `a1c508a`, which adds the matched-game play-time merge. The local checkout has no `v1.2.4` tag, and I could not verify the GitHub tag from this environment. Settings links to the version tag through `AppInfo.kt:10–13` and `SettingsActivity.kt:208–215`. Confirm the exact paid source is publicly available at that link before distribution. The repository tracks the melonDS source and its license. [GNU GPL v3, section 6](https://www.gnu.org/licenses/gpl-3.0.en.html#section6)
- **Packaged licenses.** I read the manifests in `store/dsden-1.2.4-v10.aab` and `store/lite/dsdenlite-1.2.3-v9.aab`. They identify the expected packages and version codes. Both contain the GPL text under `base/assets/LICENSE.txt` and Apache `LICENSE.txt` and `NOTICE.txt` under `base/root/META-INF/`. Only the inspected Lite bundle declares the migration provider. These are local artifact checks. I did not verify which files are queued in Play.
- No code, builds, devices, or Play Console state were changed. No API 26–36 device matrix was run. This report was the only file created.
