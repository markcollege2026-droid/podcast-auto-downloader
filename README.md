# Podcast Fetcher

An Android app that lets you **search for a podcast by name, subscribe with one tap** (the RSS
feed is discovered for you), **checks that feed in the background**, and **notifies you when a new
episode appears**. Notifications offer to download the episode. Everything you have not acted on
yet lives in an **Inbox**; downloaded episodes can be **shared through the Android share sheet**
(Quick Share / Bluetooth / any audio app) and the local file can be deleted once you confirm the
transfer went through.

- Kotlin, Jetpack Compose (Material 3), single activity, Navigation Compose
- `minSdk 26`, `targetSdk 34`, `compileSdk 34`
- Gradle Kotlin DSL + version catalog (`gradle/libs.versions.toml`)
- WorkManager, OkHttp, Room, DataStore (Preferences), kotlinx.serialization, XmlPullParser, Coil
- Package name: `com.example.podcastfetcher`

---

## Table of contents

1. [Building](#building)
2. [CI](#ci)
3. [Downloading and installing the release APK](#downloading-and-installing-the-release-apk)
4. [How the app works](#how-the-app-works)
5. [Architecture](#architecture)
6. [Data model](#data-model)
7. [Notifications and channels](#notifications-and-channels)
8. [Downloads](#downloads)
9. [Sharing and deleting after share](#sharing-and-deleting-after-share)
10. [Network security](#network-security)
11. [Tests](#tests)
12. [Decisions and trade-offs](#decisions-and-trade-offs)
13. [Known limitations](#known-limitations)

---

## Building

Requirements: JDK 17 (JDK 21 also works), Android SDK with platform 34 and build-tools 34.0.0, and
the Gradle wrapper (committed).

```bash
# from the repository root
./gradlew testDebugUnitTest     # unit tests
./gradlew assembleDebug         # debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease       # release APK -> app/build/outputs/apk/release/app-release.apk
./gradlew lintRelease           # lint report -> app/build/reports/lint-results-release.*
```

The debug keystore is committed at `app/debug.keystore` (alias `androiddebugkey`, store and key
password `android`, validity 10000 days) and is used by `signingConfigs.debug`. Every build —
local or CI — is therefore signed with the same key, so a new APK installs over an older one
without uninstalling. If the keystore is ever missing, CI regenerates it before building.

Debug builds have R8/ProGuard **disabled** (`isMinifyEnabled = false`).

The `release` build type builds the **real release variant** (not a renamed debug build): also
with R8 disabled, **not debuggable**, and **signed with the same committed debug keystore**
(`signingConfig = signingConfigs.debug` — alias `androiddebugkey`). There is no production
keystore in this repository by design; see
[Downloading and installing the release APK](#downloading-and-installing-the-release-apk) for
what that means for distribution.

### CI

`.github/workflows/build.yml` runs on every push (all branches and tags), on pull requests and
on `workflow_dispatch`:

1. checkout
2. JDK 17 (temurin)
3. `android-actions/setup-android` (installs the command line tools and accepts the SDK licences)
4. install `platforms;android-34` and `build-tools;34.0.0`
5. export `ANDROID_HOME` / `ANDROID_SDK_ROOT`
6. `gradle/actions/setup-gradle` pinned to Gradle 8.9 (matching the wrapper), using the
   open-source `basic` cache provider
7. regenerate the wrapper jar *only if* it is missing
8. regenerate `app/debug.keystore` *only if* it is missing
9. `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintRelease`
   in one invocation (unit tests, both variants, and lint)
10. **verify both APKs** — each file exists; `apksigner verify --print-certs` reports the
    committed debug key (`CN=Android Debug`); for the release APK, `aapt dump badging` must show
    package `com.example.podcastfetcher` with its version name/code, and the manifest must **not**
    carry the debuggable flag. Sizes and SHA-256 hashes go to the log and the run summary
11. write a run summary (test counts per class + APK sizes/SHA-256 hashes) and upload
    `unit-test-report`, `app-debug-apk` and `app-release-apk` (14-day retention); lint and test
    totals are also emitted as run annotations

A separate **`release` job** runs only when a **tag** is pushed (and only after `build` and both
`instrumentation` jobs succeed): it downloads `app-release-apk`, records its size and SHA-256,
and publishes a **GitHub Release** for that tag with the APK attached
(`podcast-fetcher-<tag>-release.apk`). It needs `contents: write` via the built-in
`GITHUB_TOKEN` — **no repository secrets** are used.

**Getting the APK:** for normal use, download from the
**[Releases page](https://github.com/markcollege2026-droid/podcast-auto-downloader/releases)**
(see the next section). For CI artifacts of any run, open the **Actions** tab → pick the
“Android CI” run → download `app-debug-apk` or `app-release-apk` from **Artifacts**. Trigger a
run by hand with **Run workflow**; publish a release with `git tag v1.0 && git push origin v1.0`.

---

## Downloading and installing the release APK

**Download.** Open the
[Releases page](https://github.com/markcollege2026-droid/podcast-auto-downloader/releases),
pick the latest release, and download the attached APK asset
(`podcast-fetcher-<tag>-release.apk`, e.g. `podcast-fetcher-v1.0-release.apk`). Every asset is
built by CI from the tagged commit: the `release` variant, signature- and metadata-verified
before it is uploaded — no local build needed.

**Install (sideload).**

1. Get the `.apk` onto the device (browser download, cable, share sheet, …).
2. Open it. Android blocks installs from unknown sources by default, so the system shows
   *“For your safety, your phone currently isn't allowed to install unknown apps from this
   source”* — tap **Settings** and allow installs **from the app you are installing *from***
   (your browser, Files app, etc.). That permission is per-source and can be revoked afterwards.
3. Open the file again and tap **Install**. With a computer, the equivalent is
   `adb install -r podcast-fetcher-v1.0-release.apk`.

**This APK is signed with the Android debug key** — the committed `app/debug.keystore`
(alias `androiddebugkey`), exactly the same key every debug build uses. Two consequences:

* A release APK installs **over** an earlier debug or release APK without uninstalling
  (same key, same package).
* It is **not** a production / Play-store signature. This artifact exists for convenient
  testing and direct distribution. A future production-signed release would use a
  **different** key and could not update this APK in place — it would require uninstalling
  first, or signing with the same debug key.

**What this build is** (verified by CI before upload): package `com.example.podcastfetcher`,
version name and version code from `app/build.gradle.kts` (currently `1.0` / `1`),
`minSdk 26` / `targetSdk 34`, release variant, **not debuggable**, R8 disabled.

**Permissions and background behaviour** (straight from `AndroidManifest.xml` and the
scheduler): `INTERNET` and `ACCESS_NETWORK_STATE` (feed checks and downloads);
`POST_NOTIFICATIONS` (requested at runtime on Android 13+ — without it the app works but never
notifies); `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` (download progress); and
`WRITE_EXTERNAL_STORAGE` declared up to API 28 only (downloads use app-specific storage, so no
storage permission is needed on modern devices). Feed checks run in the background through
WorkManager (`check_podcasts_periodic`, interval and Wi-Fi-only constraints configurable in
Settings — details in [How the app works](#how-the-app-works)).

---

## How the app works

### 1. Search and subscribe

* **Search screen** — a debounced (400 ms) text field queries **two public directories at once**
  (the same combination the Tempo app searches), with no API key:
  * **Apple iTunes Search** — `GET https://itunes.apple.com/search?media=podcast&entity=podcast&limit=25&term=<query>`.
    Reads `collectionName`, `artistName`, `artworkUrl600` (falling back to `artworkUrl100`) and
    `feedUrl`.
  * **fyyd** — `GET https://api.fyyd.de/0.2/search/podcast?term=<query>&count=24`. Reads `title`,
    `author`, `xmlURL` and `smallImageURL` (falling back to `thumbImageURL`, then `imgURL`).

  Apple answers first and fyyd follows, de-duplicated by feed URL, so the familiar top results stay
  put while shows Apple's catalogue does not carry are still found. A directory that is down or
  slow never fails the search on its own: the other answer is shown and the failure is only
  reported when nothing came back at all. **Results with no `feedUrl` (or a non-http feed URL) are
  hidden** in either source, because there would be nothing to subscribe to.
* Tapping a result opens a **detail bottom sheet** with artwork, author, the discovered feed URL,
  and a **Subscribe** button. The user never types an RSS URL.
* **"RSS URL" fallback** in the top bar opens a dialog to enter a feed URL manually. Only
  `http://` and `https://` are accepted (a scheme-less value gets `https://` prepended; any other
  scheme is rejected). The feed is actually fetched and parsed before subscribing: a URL that does
  not parse as a feed is rejected with a message.
* Offline and error states show a clear message with a **Retry** button. Network exceptions,
  non-2xx responses and parse errors are all converted to user-readable text; the app never
  crashes on a bad response.
* **Subscriptions screen** lists all subscriptions with subscriber state (inbox count, downloaded
  count, last check, last error), a per-podcast **Check** button and **Unsubscribe** (with
  confirmation, also deletes that podcast's local files).
* Multiple subscriptions are fully supported; every feature below is per podcast.

### 2. "Only since I installed" baseline

* On **subscribe**, the feed is fetched once and **every existing episode GUID is stored with
  status `IGNORED_OLD`** — the baseline. Those episodes never appear in the Inbox and never
  notify.
* On **later checks**, an episode becomes `NEW` only when its GUID is not in the database.
* As a safety net, an unknown GUID whose `pubDate` is **earlier than `subscribedAt`** is also
  stored as `IGNORED_OLD` (for feeds that add an old episode later). Episodes without a `pubDate`
  are treated as new when their GUID is unknown.
* Episodes with no playable enclosure (`audioUrl == null`) are recorded (so their GUID is known)
  but never placed in the Inbox.
* The baseline logic is pure Kotlin in `domain/EpisodeClassifier.kt` and is unit tested.

### 3. Background checking

* **One unique `PeriodicWorkRequest`** named `check_podcasts_periodic` with
  `ExistingPeriodicWorkPolicy.KEEP`, scheduled by `work/CheckScheduler.kt` at app start and
  whenever a relevant setting changes. Because KEEP is used on every app start, the interval is
  not reset and checks are not starved.
* **Interval** is selectable in Settings: 15 min, 30 min, 1 h, 3 h, 6 h, 12 h, 24 h (default 1 h).
* **Constraints**: network connected; optional **Wi-Fi only** swaps the constraint to
  `NetworkType.UNMETERED`.
* **Conditional requests**: the ETag/Last-Modified from the last successful fetch are sent as
  `If-None-Match` / `If-Modified-Since`; a **304 means "no change"** and ends the check for that
  podcast without parsing anything.
* **Exponential backoff** (`BackoffPolicy.EXPONENTIAL`, 30 s initial) is configured on the
  periodic, one-time and download requests, and the check worker returns `retry` when any podcast
  failed so WorkManager backs off. Individual failures are also recorded on the podcast row
  (`lastError`) and shown in Subscriptions.
* **"Check now"** on the main screen enqueues a one-time `CheckPodcastsWorker` immediately.
* New episodes are inserted with status `NEW`, then notified (see below). With **auto-download**
  enabled, each new episode is also enqueued for download right away — and still notified.

### 4. Inbox

The main screen is the **Inbox** with three tabs / filters:

| Tab | Statuses shown |
|---|---|
| Inbox | `NEW`, `DOWNLOADING`, `FAILED` |
| Downloaded | `DOWNLOADED`, `SHARE_PENDING` |
| Dismissed | `DISMISSED` |

* Inbox is newest first (by pubDate, then discovery time) and shows artwork, podcast name, title,
  date, duration and size when the feed provides them.
* Per episode: **Download** (or **Retry** after a failure, **Cancel** while downloading) and
  **Dismiss**.
* **Swipe-to-dismiss with Undo** — swiping an Inbox row from end to start (or tapping **Dismiss**)
  shows a snackbar with an *Undo* action that restores the episode to `NEW`.
* Dismissed episodes are **kept in the DB** with status `DISMISSED`, so they never come back as
  "new"; the Dismissed tab lists them with **Restore to Inbox**.
* **Dismiss all** with a confirmation dialog (marks every `NEW` episode `DISMISSED`).
* While a download runs the card shows a progress bar; failed episodes show the failure reason.

### 5. Notifications

* Two channels are created in `core/Notifications.kt`:
  * **"New episodes"** — `IMPORTANCE_DEFAULT`
  * **"Downloads"** — `IMPORTANCE_LOW` (progress and completion)
* Each new episode produces a notification **titled with the episode title**, with the podcast
  name as sub-text, artwork as the large icon (fetched and cached off the main thread; missing
  artwork is fine), and **two actions**:
  * **Download** — a `BroadcastIntent` to `work/NotificationActionReceiver`, which marks the
    episode `DOWNLOADING` and enqueues the download worker **without opening the app**.
  * **Dismiss** — same receiver: marks the episode `DISMISSED` and cancels the notification.
* Tapping the **body opens the Inbox** (activity intent, single-top; a launched tab/extra is
  consumed by the Inbox screen).
* When a check finds **several** new episodes they are all posted and grouped under a single
  **summary notification** ("N new episodes"). The summary is removed once no child remains.
* `POST_NOTIFICATIONS` is requested at runtime on API 33+ the first time the app opens (tracked in
  DataStore so it is asked once). If it is denied the app still works — notifications are simply
  skipped.
* PendingIntents are `FLAG_IMMUTABLE` everywhere except the share-chooser callback, which
  *requires* `FLAG_MUTABLE` on API 31+.

### 6. Downloads

* Triggered from the Inbox, from the notification **Download** action, or from the Downloaded tab
  (re-download of a deleted file).
* One **unique `OneTimeWork` per episode** (`download_episode_<id>`, `ExistingWorkPolicy.KEEP`),
  enqueued with `setExpedited(...)` and running as a **foreground** worker with a **progress
  notification** showing a percentage and a **Cancel** action.
* **Foreground service type (Android 14).** Apps targeting API 34 must declare
  `android:foregroundServiceType` for every foreground service, or `startForeground()` throws
  `MissingForegroundServiceTypeException`. WorkManager promotes a worker through its own
  `androidx.work.impl.foreground.SystemForegroundService`, which work-runtime 2.9.1 ships
  **without** a type and does not catch that exception — so the app merges one in:
  `<service android:name="androidx.work.impl.foreground.SystemForegroundService"
  android:foregroundServiceType="dataSync" tools:node="merge"/>`, backed by the
  `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` permissions. `DownloadEpisodeWorker`
  also passes `FOREGROUND_SERVICE_TYPE_DATA_SYNC` in its `ForegroundInfo` (API 29+) and
  overrides `getForegroundInfo()` so expedited work has one on older releases too. Promotions are
  best-effort: a refusal from the system (background-start limits, revoked notification
  permission) leaves the transfer running without the progress notification instead of crashing.
* The file is **streamed to a `.part` temp file** in app-specific external storage
  (`getExternalFilesDir(null)/podcasts`), so **no storage permission is needed**.
* **Resuming**: if a `.part` file exists, the request is sent with `Range: bytes=<n>-`; a `206`
  with a matching `Content-Range` start appends, a `200` restarts from scratch, and a `416`
  discards the partial file.
* Redirects are followed (OkHttp default), `Accept-Encoding: identity` is sent so `Content-Length`
  matches the byte count, and the final size is **verified against `Content-Length` /
  `Content-Range` total and the feed's `length`** when known. A mismatch is a failure, not a
  silently corrupt file.
* On success the temp file is **renamed** into place (with a copy fallback if rename fails across
  mount points); file names are **sanitised** (`EpisodeStorage.sanitize`) and made unique per GUID.
* Status flow: `NEW → DOWNLOADING → DOWNLOADED`, or `FAILED` with the reason stored on the row
  (shown on the card, with **Retry**). Cancelling returns the episode to `NEW` and keeps the
  partial file so a later attempt can resume.
* Downloaded episodes leave the Inbox and appear in the **Downloaded** tab. Each can be played in
  an external player via `ACTION_VIEW` on a FileProvider URI (or delete the file).

### 7. Sharing, and deleting after sharing

* Each downloaded episode has a **Share** button. The app exposes the file through a **FileProvider**
  (`authority = ${applicationId}.fileprovider`, `res/xml/file_paths.xml` with `external-files-path`
  for `podcasts/`), and launches
  `Intent.createChooser(ACTION_SEND, type = <audio MIME type>, EXTRA_STREAM = content URI)` with
  `FLAG_GRANT_READ_URI_PERMISSION`. Quick Share (Nearby Share), Bluetooth and any other
  audio-capable app on the device appear in the sheet automatically — there is no custom Bluetooth
  stack.
* An `IntentSender` (a `PendingIntent` to `work/ShareResultReceiver`, `FLAG_MUTABLE` on API 31+)
  is passed as `EXTRA_CHOSEN_COMPONENT_INTENT_SENDER` so the app learns **which component** the
  user picked and stores it in `sharedTarget`.

**The limitation, handled explicitly:** Android never tells the sharing app whether a Quick Share
or Bluetooth transfer *finished*, and the target app reads the file *while* transferring. Deleting
the file the instant a target is chosen would corrupt the transfer. Therefore:

1. When the chooser reports a chosen target the episode becomes **`SHARE_PENDING`** and the file is
   **kept**.
2. When the user returns to the app (`onResume`, which also arms the 60 s timer if the app stays
   open), a **bottom sheet** asks *"Did the episode send successfully?"* with **Yes, delete the
   file**, **No, keep it**, and **Ask me later**.
3. **Yes** deletes the file, sets **`SHARED_AND_DELETED`** and removes the episode from the
   Downloaded tab. The DB row is kept, so the episode never returns to the Inbox.
4. **No** returns the episode to `DOWNLOADED` with the file intact.
5. **Ask me later** leaves it in `SHARE_PENDING`, where it shows a **Resolve** badge in the
   Downloaded tab so the dialog can be reopened at any time.
6. Settings has **"Delete automatically after sharing (no confirmation)"**, **off by default**. When
   on, the file is deleted **2 minutes after** the chooser target was selected **and only after the
   app has been resumed at least once since then** — reducing (not eliminating) the risk of cutting
   off a slow transfer. The trade-off is spelled out in the setting's description text.
7. A manual **Delete file** action with a confirmation dialog is also available on every downloaded
   episode (same `SHARED_AND_DELETED` end state).

### 8. Settings

| Setting | Default | Effect |
|---|---|---|
| Check interval | 1 hour | Reschedules the periodic check (15 m / 30 m / 1 h / 3 h / 6 h / 12 h / 24 h) |
| Wi-Fi only | off | Switch the check constraint to `NetworkType.UNMETERED` |
| Only while charging | off | Automatic downloads enqueued by a background check wait for a charger (a charging constraint is added, which is why those requests are not expedited). Manual downloads and the notification **Download** button always start immediately |
| Auto-download new episodes | off | New episodes are enqueued for download when found (still notified); honours the Wi-Fi only / charging settings |
| Delete automatically after sharing | off | See the share flow above |
| Storage usage | — | Readout of bytes in the episode directory, plus notification-permission status |

---

## Architecture

```
app/src/main/java/com/example/podcastfetcher/
├── PodcastFetcherApp.kt        Application, on-demand WorkManager config, channels, schedule
├── AppContainer.kt             Manual DI container shared by UI, workers and receivers
├── MainActivity.kt             Single activity, Navigation Compose host
├── core/
│   ├── EpisodeStorage.kt       File layout, name sanitisation, size/cleanup
│   ├── EpisodeDownloader.kt    Resumable streaming download with size verification
│   ├── Notifications.kt        Channels, ids, PendingIntent helpers, artwork fetch
│   ├── NewEpisodeNotifier.kt   Per-episode notifications + group summary
│   └── ShareHelper.kt          Share-sheet / play intents via FileProvider
├── data/
│   ├── api/                    ITunesApi + FyydApi (kotlinx.serialization), PodcastSearchEngine
│   │                            (multi-directory merge), FeedFetcher (conditional GET)
│   ├── parser/                 RssParser (XmlPullParser), FeedDateParser, MimeTypes
│   ├── db/                     Room entities, DAOs, AppDatabase (+ exported schemas)
│   ├── model/                  Pure data classes: ParsedFeed, ParsedEpisode, EpisodeStatus…
│   └── repo/                   PodcastRepository, EpisodeRepository, SettingsRepository
├── domain/
│   ├── EpisodeClassifier.kt    "Only since I installed" baseline logic (pure)
│   └── ShareStateMachine.kt    Share pending → deleted/kept decisions (pure)
├── ui/
│   ├── inbox/                  Inbox + tabs, share prompt sheet, ViewModel
│   ├── search/                 Search screen, detail sheet, manual RSS dialog
│   ├── subscriptions/          Subscription list, per-podcast check, unsubscribe
│   ├── settings/               All toggles and storage readout
│   ├── common/                 Artwork, message states, formatters
│   └── theme/                  Material 3 theme
└── work/
    ├── CheckPodcastsWorker.kt  Periodic + one-time feed checks
    ├── DownloadEpisodeWorker.kt Foreground download with progress/cancel
    ├── CheckScheduler.kt       WorkManager scheduling helpers
    ├── NotificationActionReceiver.kt  "Download"/"Dismiss" from notifications
    └── ShareResultReceiver.kt  Chooser result callback
```

Design points:

* **Layers are strict**: `data` and `domain` have no Compose/Android-UI dependencies;
  `domain` classes are pure Kotlin and unit tested directly; `ui` talks to repositories through
  ViewModels; `work` uses the same repositories.
* **Manual DI** (`AppContainer`) instead of Hilt: one less code generator, trivial to test and to
  reason about. It is reached through `PodcastFetcherApp.container` by the activity, workers and
  receivers alike.
* **WorkManager is initialised on demand** via `Configuration.Provider` (the default initializer is
  removed from the manifest), so `BroadcastReceiver`s never touch uninitialised WorkManager state.
* **Nothing crashes on bad input**: network errors, non-2xx responses, malformed XML, malformed
  JSON and exceptions inside receivers are caught and converted into messages or recorded on the
  podcast/episode row.

## Data model (Room)

`PodcastEntity` (`podcasts`):

| Column | Notes |
|---|---|
| `id` | PK, autogenerate |
| `title`, `author`, `artworkUrl` | from the feed, with the iTunes hit as fallback |
| `feedUrl` | unique index — subscribing twice is a no-op |
| `etag`, `lastModified` | conditional-request validators |
| `subscribedAt`, `lastCheckedAt` | epoch millis; `subscribedAt` anchors the baseline rule |
| `lastError` | last check failure, cleared on success |

`EpisodeEntity` (`episodes`, FK → `podcasts.id` with `ON DELETE CASCADE`):

| Column | Notes |
|---|---|
| `id` | PK, autogenerate |
| `podcastId`, `guid` | unique index on `(podcastId, guid)` |
| `title`, `description`, `pubDate`, `audioUrl`, `mimeType`, `sizeBytes`, `durationSec` | feed data |
| `status` | `IGNORED_OLD`, `NEW`, `DISMISSED`, `DOWNLOADING`, `DOWNLOADED`, `FAILED`, `SHARE_PENDING`, `SHARED_AND_DELETED` |
| `localPath` | absolute path of the downloaded file (null when none) |
| `discoveredAt` | when this row was first seen |
| `sharedTarget`, `sharePendingSince` | share-sheet target and the timestamp that drives the prompt |
| `errorMessage`, `artworkUrl`, `link` | failure reason, per-episode artwork, web page |

* Enums are stored by `name` via a `TypeConverter`, so reordering an enum cannot corrupt data.
* `exportSchema = true`; the schema is committed at
  `app/schemas/com.example.podcastfetcher.data.db.AppDatabase/1.json` (KSP `room.schemaLocation`).
* **`fallbackToDestructiveMigration` is deliberately NOT used.** `AppDatabase.MIGRATIONS` is an
  empty array today (schema version 1) and is where future `Migration` objects go; a missing
  migration fails loudly instead of wiping the user's Inbox.

## Tests

Run with `./gradlew testDebugUnitTest` (227 tests in the sources, all passing in CI — the CI
run summary lists per-class counts). Fixtures live in `app/src/test/resources/fixtures/`.

| Test class | Covers |
|---|---|
| `RssParserTest` | normal RSS fixture (channel + items, durations, dates, artwork), missing `<guid>` (stable synthetic GUID), missing `<enclosure>`, malformed XML (keeps what parsed), non-feed HTML, empty/garbage input, Atom feeds, duration formats, date formats |
| `ITunesApiParsingTest` | iTunes JSON fixture: results without `feedUrl`, with a non-http URL and without a name are dropped; artwork fallback; unknown fields; malformed JSON raises a `SearchException` |
| `FyydApiParsingTest` | fyyd JSON fixture: rows without `xmlURL`, with `ftp://` or without a title are dropped; small→thumb artwork fallback; duplicate feeds collapsed; malformed JSON raises a `SearchException` |
| `SearchNetworkingTest` | MockWebServer: both directory clients perform their request **off the caller's thread** (the main-thread regression), the documented query shape for each directory, and an HTTP error surfacing as a `SearchException` instead of a crash |
| `PodcastSearchEngineTest` | Apple-first merge with fyyd recall; a query Apple misses is still answered; duplicate feeds collapse across sources; one failed directory does not fail the search; every-failure message names both directories; query trimming/collapsing; blank queries never hit the network; sources queried in parallel |
| `BaselineLogicTest` | baseline marks everything `IGNORED_OLD`; later episodes become `NEW`; known GUIDs never become new again; unknown-but-old GUIDs are ignored; boundary at `subscribedAt`; duplicate/blank GUIDs; repeated checks |
| `ShareStateMachineTest` | chooser target → `SHARE_PENDING`; Yes → `SHARED_AND_DELETED` + delete; No → `DOWNLOADED` + keep; Ask later → unchanged; both full flows; auto-delete timing (2 minutes **and** app resumed) |
| `MimeAndStorageTest` | MIME guessing/sanitising for the share sheet, file-name sanitisation, `Content-Range` parsing |
| `UrlValidationTest` | the manual RSS fallback accepts only http/https, defaults a missing scheme to https, rejects `ftp:`/`file:`/`content:`/`javascript:`, blank hosts and URLs with spaces |
| `DateParsingRegressionTest` | RFC-822 dates with a **single-digit day or hour** (`Wed, 9 Dec 2026 10:45:00 +0000`, `Wed, 9 Dec 2026 9:45:00 +0000`), named zones, day-only values, two-digit/ISO formats still working, unparseable input returning `null`, and such an old episode being classified `IGNORED_OLD` rather than `NEW` |
| `ForegroundServiceManifestTest` | the manifest override giving WorkManager's `SystemForegroundService` the `dataSync` type, the matching `FOREGROUND_SERVICE`/`FOREGROUND_SERVICE_DATA_SYNC` permissions, and `DownloadEpisodeWorker` passing that type + implementing `getForegroundInfo()` |

Since that table was written the suite has grown — search-sheet and subscribe-failure
visibility regressions, the download-worker cancellation/recovery tests, the subscription
journey (including the >10 MB feed baseline), the feed-size limit tests, and the
notification-permission journey — and CI runs them all on every push.

Because `android.util.Xml` is only a stub on the JVM, `RssParser` takes an injectable parser
factory; the tests inject kxml2 (`testImplementation(libs.kxml2)`), so the **real parser code**
runs against the fixtures.

## Network security

`res/xml/network_security_config.xml` sets `<base-config cleartextTrafficPermitted="false">`: the
app **blocks all cleartext HTTP by default**. The iTunes Search API and essentially every podcast
host are HTTPS, so **no per-domain exception is included**. Manual RSS entry still accepts
`http://` URLs, but fetching one is refused by the platform; the app detects that specific failure
and explains it ("This address uses unencrypted http://, which is blocked by the app's network
security policy") instead of showing a cryptic socket error. If you ever need a cleartext feed,
add a `<domain-config cleartextTrafficPermitted="true"><domain>host</domain></domain-config>`
entry for that exact host — nothing else is affected.

## Decisions and trade-offs

* **Gradle 8.9 + AGP 8.7.3 + Kotlin 2.0.21 + KSP 2.0.21-1.0.28**, Compose BOM 2024.12.01.
  Library versions were chosen to stay compatible with `compileSdk 34`: `androidx.core:core-ktx`
  1.13.1 and `androidx.work:work-runtime-ktx` 2.9.1 (their newer releases require compileSdk 35,
  and the spec pins compileSdk 34).
* **Kotlin 2.x Compose compiler plugin** (`org.jetbrains.kotlin.plugin.compose`) instead of the
  old `composeOptions.kotlinCompilerExtensionVersion`.
* **Manual DI** over Hilt (keeps the build light and the wiring obvious).
* **Icons are local vector drawables** (`res/drawable/ic_*.xml`), not `material-icons-extended`:
  the extended pack adds tens of thousands of generated classes to the dex for a handful of
  glyphs. Same result, much smaller APK and faster builds.
* **Synthetic GUIDs** for feed items without `<guid>`: a SHA-1 of the enclosure URL (or of
  channel + title + pubDate). Without this, such items would have to be dropped or would look
  "new" on every check. It is deterministic, so the baseline and dedupe logic keep working.
* **`FAILED` episodes live in the Inbox tab** (with a Retry button) rather than a separate tab, so a
  failed download never silently disappears from the user's view.
* **`SHARED_AND_DELETED` rows are kept forever** (they are not in any tab), which is what prevents
  an episode from being re-added to the Inbox when the feed still lists it.
* **"Only while charging"** applies to *automatic* downloads (enqueued by a background check): those
  requests get `setRequiresCharging(true)` and therefore cannot be expedited. Downloads the user
  asks for explicitly (Inbox button, notification **Download**) start immediately, because
  silently deferring an explicit tap would be surprising.
* **Old episodes must never be re-classified as new.** Three defences: (a) the baseline is
  written in the **same Room transaction** as the podcast row, so a background check can never
  see a subscribed podcast with an empty baseline; (b) date parsing accepts **single-digit day
  and hour** values — feeds such as The Daily use `Wed, 9 Dec 2026 10:45:00 +0000`, which fixed
  `dd` patterns rejected, leaving `pubDate == null`; (c) an unknown GUID is only `NEW` when it
  has a date at or after `subscribedAt` (an undated item in a later check is the remaining
  case, and the parser now gives it a real date).
* **Notification artwork** is fetched with a small `URL`/`BitmapFactory` helper instead of Coil,
  because workers need a `Bitmap` (not an image pipeline result) off the main thread; failures are
  cached as `null` so a broken artwork URL is only tried once per process.
* **Directory requests never run on the main thread**: `ITunesApi` and `FyydApi` wrap their whole
  call in `withContext(Dispatchers.IO)`. The search screen launches from `viewModelScope` (Main), so
  a blocking `execute()` there makes Android throw `NetworkOnMainThreadException` — which is why
  every query used to fail with a connection message regardless of the actual connection.
* **Search results are filtered, not scored**: directory order is kept as-is (Apple first, then
  fyyd) and only unusable entries are removed. Cross-directory duplicates collapse to the first
  occurrence.
* **`local.properties`** (with `sdk.dir`) is git-ignored; CI uses `ANDROID_HOME` from
  `setup-android`.

## Known limitations

* Android cannot confirm that a Quick Share / Bluetooth transfer actually completed — this is why
  the confirmation sheet exists and why auto-delete is opt-in and delayed.
* WorkManager's minimum periodic interval is 15 minutes; the shortest option in Settings matches it.
* Cleartext (`http://`) feeds cannot be fetched under the default network security config unless a
  per-domain exception is added (see above).
* Release APKs are signed with the **debug** key (see
  [Downloading and installing the release APK](#downloading-and-installing-the-release-apk));
  production/Play-store signing, ProGuard/R8 configuration, playback inside the app, chapter
  markers and episode filtering by keyword are out of scope.
