# Podcast Fetcher

An Android app that watches the RSS feed of **one** podcast, checks it on a schedule, and
automatically downloads the audio of every new episode.

- Kotlin, Jetpack Compose (Material 3), single activity
- minSdk 26, targetSdk 34, compileSdk 34
- WorkManager for background checks and downloads, OkHttp for networking, Room for episode state,
  DataStore for settings, XmlPullParser (kxml2) for RSS parsing
- Package: `com.example.podcastfetcher`

## What the app does

1. **Settings**: enter the feed URL (http/https only), choose a check interval
   (15 min, 30 min, 1 h, 3 h, 6 h, 12 h, 24 h), toggle **Wi-Fi only** and **Only while charging**, then **Save**.
2. **Feed parsing**: each `<item>` gives title, guid, pubDate and the `<enclosure>` url, type and length.
   - GUID falls back to `<link>`, then to the enclosure URL.
   - Items without an http(s) audio enclosure are skipped.
   - Bad dates, lengths and missing titles are tolerated. Broken XML is reported as a failed check.
3. **New-episode detection**: every GUID is stored in Room with a status: `DISCOVERED`, `DOWNLOADING`,
   `DOWNLOADED`, or `FAILED`. A GUID not yet in the database is a new episode.
4. **First run**: the first successful fetch stores the whole feed as "awaiting choice" and downloads nothing.
   You then pick one of:
   - **Download only future episodes** (the default option): all current episodes are marked seen.
   - **Download the latest N episodes**, with N from 1 to 20 (newest first).
   - **Download everything**.
5. **Conditional requests**: the feed's ETag and Last-Modified are stored and sent as
   `If-None-Match` / `If-Modified-Since`. HTTP 304 means "no changes".
6. **Downloads**: streamed in 64 KiB chunks to a partial file in the app cache. The partial file
   resumes with an HTTP `Range` request. Redirects are followed. The finished file is published to
   `Downloads/<Podcast Title>/<Episode Title>.<ext>`. The extension comes from the URL path, or from the MIME type, or defaults to `mp3`.
7. **Notifications**: `New episode downloaded: <title>` on the *New episodes* channel. Download progress
   uses a separate low-importance *Download progress* channel.
8. **Main screen**: podcast title, last check time, next scheduled check, episode list with status chips,
   and actions: **Check now**, **Retry** (failed episodes), **Download** (seen but not downloaded),
   **Delete file**.

## Project layout

```
app/src/main/java/com/example/podcastfetcher/
  PodcastApp.kt          Application: notification channels, re-enqueue the periodic check on start
  AppContainer.kt        Manual dependency container
  MainActivity.kt        Single activity hosting Compose navigation
  domain/                Models, ports (interfaces), use cases (CheckForNewEpisodes, ApplyFirstRunChoice,
                         EpisodeActions), NewEpisodeDetector, FileNames, FeedUrlValidator
  data/feed/             RssParser (XmlPullParser)
  data/network/          FeedClient (conditional GET), EpisodeDownloader (chunked, resumable)
  data/db/               Room: EpisodeEntity, EpisodeDao, AppDatabase
  data/settings/         SettingsStore (DataStore Preferences)
  data/storage/          EpisodeStorage (MediaStore on API 29+, app storage below)
  data/repository/       RoomPodcastRepository (implements the domain port)
  work/                  CheckFeedWorker, DownloadEpisodeWorker, WorkScheduler, Notifications
  ui/                    MainScreen/MainViewModel, SettingsScreen/SettingsViewModel, navigation, theme
app/src/test/            Unit tests and RSS fixtures (normal, no-guid, no-enclosure, malformed)
```

The layers are: **data** (feed parser, repository, Room, DataStore), **domain** (use cases,
pure logic), **ui** (Compose and ViewModels), and **work** (WorkManager workers). The domain layer
depends only on interfaces it defines, and the data layer implements them.

## Background checks

- A **periodic** `CheckFeedWorker` runs at the chosen interval. It uses unique work named
  `feed-periodic-check`.
  - On app start it is enqueued with **KEEP**, so an existing schedule is left alone and a missing one
    is recreated. WorkManager also persists schedules across reboots.
  - When settings are saved it is replaced with **UPDATE**, so the new interval and constraints apply.
- Network constraints come from settings: **Wi-Fi only** requires an unmetered network,
  otherwise any connection is enough. **Only while charging** adds a charging constraint.
  Feed checks triggered by **Check now** only require a connection.
- Failed checks use **exponential backoff** (starting at 30 s). Transient network errors are retried.
- Each episode gets its own **expedited one-time work** named `download-<sha1 of guid>`. Expedited
  work runs as a foreground service with the `dataSync` type and a progress notification.
  Partial files survive process death, so downloads resume.

## Downloading the APK

Every push and pull request runs `.github/workflows/build.yml`:

- **Actions**: open the latest run of the *Build* workflow and download the
  `podcastfetcher-debug-<short-sha>` artifact (kept for 30 days).
- **Releases**: pushes to `main` publish the APK to the **latest-debug** release.

The workflow runs unit tests, builds `app/build/outputs/apk/debug/app-debug.apk`, renames it to
`podcastfetcher-debug-<short-sha>.apk`, checks it with `apksigner verify --print-certs`, and prints the
signing certificate digest.

## Sideloading

1. Download the APK, either from the Actions artifact (unzip it first) or from the latest-debug release.
2. On the phone, allow installs from your browser or file manager when prompted.
3. Open the APK and install. Updates install over the previous build because every build is signed
   with the same committed debug key.

## Setting the feed URL

Open **Settings**, paste the RSS feed URL of the podcast, pick an interval, and tap **Save**.
Only one feed is supported. Changing the URL resets the first-run state, so the next check asks the
first-run question again.

## Signing and scope

- The APK is **debug-signed** with `app/debug.keystore` (alias `androiddebugkey`, store and key
  password `android`, valid for 10000 days). The keystore is committed on purpose so that every build has
  the same signature. **This is not a release key, and this app is not for the Play Store.**
- ProGuard/R8 is disabled for the debug build. The release build type is out of scope.
- Cleartext HTTP is blocked by `network_security_config.xml`, so the feed and the enclosures must use https.
- No storage permission is requested. On Android 10+ files go through MediaStore. On Android 8/9 files go
  to the app's external Downloads folder.
- The app icon is an adaptive icon drawn in vector XML. There are no binary image assets.

## Building locally

```bash
./gradlew testDebugUnitTest   # unit tests (RSS parser, new-episode detection, helpers)
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and the Android SDK (platform 34). The Gradle wrapper pins Gradle 8.7.

## Decisions and limitations

- **First-run pending state**: until you answer the first-run question, new episodes found by later
  checks are also held as pending. Your answer applies to all of them.
- **Manual "Download" button**: available for episodes that are seen but not downloaded
  (for example after "future only" or after deleting a file).
- **Delete file** keeps the episode row and marks it as seen, so it is not downloaded again automatically.
- **Local file storage**: the partial file is kept in the app cache and copied into MediaStore once the
  download completes. This is a copy, not a rename, because MediaStore cannot be resumed.
- **Feed format**: RSS 2.0 (with the iTunes namespace) and RSS 1.0 (RDF) are supported. Atom is not.
- **http feeds** are blocked by the cleartext policy, so such a feed will show a network error.
- **Verification**: the authoritative build is GitHub Actions. The unit tests and `assembleDebug` pass there,
  and the APK signature is checked with `apksigner`. The sandbox used to write this project could not reach
  Google's Maven repository, so Gradle could not be run locally.
- **Untested paths**: the `latest-debug` release step runs only on `main`, and the on-device behaviour
  (MediaStore writes, notifications, background timing) has not been exercised on a phone.
