# WeightWatcher

An Android home screen widget that shows how long ago you last logged a type of health data (weight, heart rate, blood pressure, etc.) in Health Connect.

## Features

- **1x1 Home Screen Widget**: Shows the data type's icon and the time since its last record (in minutes, hours after 1 hour, days after 72 hours, or years after 365 days), updating live while the app is asleep via `RemoteCompose` (`RemoteViews.DrawInstructions`) on Android 16+ and `<Chronometer>` (under 1 hour) on Android 14–15. The icon is in the theme's primary colour up to 20 hours, and in the error colour after that.
- **Multiple Data Types**: Each widget tracks one data type, picked when adding the widget (from the launcher or via the app's pin button) and changeable later by reconfiguring it. Read permission is requested per data type.
- **Incremental Sync**: Polls the Health Connect [Changelog API](https://developer.android.com/reference/kotlin/androidx/health/connect/client/HealthConnectClient#getChanges(kotlin.String)) every 30 minutes via `WorkManager`, with a separate changes token per data type.
- **Tap to Refresh**: Tapping the widget triggers an immediate sync (or opens the permission setup screen if permissions are missing).

## Project Structure

```text
.
├── flake.nix                                    # Nix dev shell & CI environment (Gradle 9, JDK 25, Android SDK 37)
└── app/
    ├── build.gradle.kts                         # App build config and dependencies
    ├── proguard-rules.pro                       # R8 rules for Protobuf Lite and Glance callbacks
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── java/dev/daw/weightwatcher/
        │   │   ├── MainActivity.kt              # Compose UI for picking a data type, requesting permissions, and pinning/configuring widgets
        │   │   ├── DataType.kt                  # Supported data types: record classes, names, icons and permissions
        │   │   ├── WeightGlanceWidget.kt        # Widget coordinator, per-widget data type state, and SDK-level backend routing
        │   │   ├── WeightGlanceWidgetReceiver.kt
        │   │   ├── WidgetPinReceiver.kt         # Stores the data type of a widget pinned from the app
        │   │   ├── widgetDataType.kt            # Per-widget Preferences/Intent/ActionParameters data type encoding
        │   │   ├── widget/
        │   │   │   ├── WidgetState.kt           # Shared widget display and click-action state machine
        │   │   │   ├── glance/                  # Android 14–15 Jetpack Glance + <Chronometer> widget backend
        │   │   │   └── remotecompose/           # Android 16+ standalone RemoteCompose (DrawInstructions) widget backend
        │   │   ├── SyncManager.kt               # Health Connect queries and Proto DataStore persistence
        │   │   ├── WeightWorker.kt              # WorkManager CoroutineWorker for periodic/one-off syncs
        │   │   ├── WeightWatcherApplication.kt  # Hilt application; migrates widgets from older versions
        │   │   ├── PermissionsRationaleActivity.kt
        │   │   ├── AppModule.kt                 # Hilt bindings for DataStore and WorkManager
        │   │   ├── HealthConnectAccess.kt       # Health Connect status and client, set up off the main thread
        │   │   ├── HealthConnectModule.kt       # Hilt binding for HealthConnectAccess
        │   │   ├── ProtoSerializer.kt           # Generic DataStore serializer for Protobuf Lite messages
        │   │   ├── Theme.kt                     # Material 3 dynamic color theme
        │   │   └── timestamps.kt                # java.time.Instant <-> protobuf Timestamp conversions
        │   └── proto/
        │       └── sync_settings.proto          # Per-data-type changes token, last record time and sync status
        └── test/java/dev/daw/weightwatcher/
            ├── MainActivityTest.kt              # Robolectric Compose UI tests
            ├── DataTypesTest.kt                 # Data type property tests
            ├── SyncManagerTest.kt               # Sync and change-processing tests
            ├── SyncManagerRecordTimeTest.kt     # Record time extraction for each data type
            ├── WeightGlanceWidgetTest.kt        # Widget staleness and data type resolution
            ├── WeightGlanceWidgetStateTest.kt   # Robolectric tests for per-widget Glance state
            ├── WeightGlanceWidgetReceiverTest.kt
            ├── WeightWorkerTest.kt              # Sync-running state from WorkManager
            ├── FakeHealthConnectAccess.kt       # Test double for HealthConnectAccess
            ├── TimestampsTest.kt                # Instant/Timestamp conversion unit tests
            ├── testRecords.kt                   # Sample Health Connect records for tests
            └── testWidgets.kt                   # Robolectric widget and WorkManager helpers
```

## Building and Development

Builds and dependencies are managed with **Gradle**. Development and CI use **Nix** (`flake.nix`) to provide a pinned toolchain (Gradle 9, JDK 25, Android SDK 37, and emulator) and to generate `gradle.properties` with Nix store paths. No Gradle wrapper (`gradlew`) is checked into the repository so the Gradle version stays in sync with `nixpkgs`.

While building outside Nix isn't officially supported, any recent Gradle 9 installation with JDK 25 and Android SDK 37 (`ANDROID_HOME`) should be able to build the project directly.

### Common Gradle Commands

```bash
# Run unit tests and verify Roborazzi widget screenshot goldens (app/src/test/snapshots/)
gradle test verifyRoborazziDebug

# Install the debug build onto a connected device or running emulator
gradle installDebug

# Build an unsigned release APK (e.g. for F-Droid), or debug-sign it for local installation
gradle assembleRelease
gradle assembleRelease -PdebugSignRelease=true
adb install --user 0 app/build/outputs/apk/release/app-release.apk

# Force the Glance + Chronometer fallback even on Android 16+ (R8 strips RemoteCompose in release)
gradle assembleDebug -PwidgetRenderer=glance
gradle assembleRelease -PwidgetRenderer=glance

# Update Roborazzi widget screenshot goldens and preview them in a grid in Kitty (works over SSH)
gradle recordRoborazziDebug
./scripts/show_snapshots.sh
```

Build outputs are written to:
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release-unsigned.apk` (or `app-release.apk` with `-PdebugSignRelease=true`)

### Using the Nix Dev Shell

1. Enter the development shell with `nix develop` (or run `direnv allow` if using [direnv](https://direnv.net/) / [nix-direnv](https://github.com/nix-community/nix-direnv)).
   - The shell hook sets `ANDROID_HOME`, `ANDROID_SDK_ROOT`, and `JAVA_HOME`, and symlinks `gradle.properties` to the Nix store.
2. Run any of the `gradle` commands above (or single-shot via `nix develop --command gradle test`).
3. To launch the Nix-provisioned Android emulator, run `emulator-run` inside `nix develop`. This creates a `weightwatcher` AVD if needed and boots it.

### Building Without Nix

When running Gradle outside `nix develop` (where `gradle.properties` is not generated), provide your Android SDK path, a JDK 25 installation, and sufficient daemon heap for R8/Lint:

```bash
ANDROID_HOME=~/Android/Sdk \
JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 \
GRADLE_OPTS="-Dorg.gradle.jvmargs=-Xmx4096m" \
  gradle test assembleDebug assembleRelease
```

## License

This project is licensed under the Mozilla Public License 2.0. See [`LICENSE`](LICENSE) for details.

Icons in [`app/src/main/res/drawable/`](app/src/main/res/drawable/) are from [Material Symbols](https://fonts.google.com/icons) by Google, licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
