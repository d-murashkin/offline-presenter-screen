# Developing Offline Presenter Screen

[Back to the user guide](../README.md)

Run the commands below from the repository root. The Android application ID is `io.github.d_murashkin.presenter`. Android treats the earlier `dev.presentapp` build as a separate app. Debug and release builds with the same ID but different signing keys cannot update each other. Uninstalling deletes the private PDF copy and saved progress.

## Build

Pinned baseline: JDK/JVM 17, Gradle 8.14.8 wrapper, AGP 8.13.2, Kotlin/Compose compiler 2.2.21, Compose BOM 2025.08.01, Activity 1.10.1, Lifecycle 2.9.3, coroutines 1.10.2, AndroidX Core 1.15.0. Version catalog: [`gradle/libs.versions.toml`](../gradle/libs.versions.toml).

Install a full JDK 17 and the Android SDK. Set `JAVA_HOME` to your JDK and `ANDROID_HOME` to your SDK, and add `$JAVA_HOME/bin` and `$ANDROID_HOME/platform-tools` to `PATH`. Install SDK platform `android-36`, build-tools `35.0.0`, and platform-tools, and accept the applicable SDK licenses. If needed, set `sdk.dir` in the ignored `local.properties` file.

### Debug build for development

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
# With API 26 and API 36 emulators/devices connected:
./gradlew :app:connectedDebugAndroidTest
```

To install on one connected device with USB debugging authorized, run `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Do not distribute the debug APK as a release.

The instrumentation suite uses Android's platform legacy test runner, not production import shortcuts. It exercises real private filesystem transactions, platform PDF validation, interruption cleanup, cancellation, and concurrent progress writes. Pure tests cover timer arithmetic/rounding, slide-number boundaries, aspect fitting, and bitmap pixel limits.

### Release build and local signing

Build and check the unsigned APK with the repository's Gradle wrapper:

```sh
./gradlew :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
```

For your own distribution, set `PRESENTER_KEYSTORE` to the absolute path of your PKCS#12 keystore outside the repository and `PRESENTER_KEY_ALIAS` to its signing alias. A build signed with your own key cannot update the official APK. Enter passwords only at the prompt in a private terminal.

The following commands check alignment, align a separate copy if needed, and write the signed APK to a fresh temporary directory.

```sh
(
  set -eu
  : "${PRESENTER_KEYSTORE:?Set the path to your PKCS#12 keystore}"
  : "${PRESENTER_KEY_ALIAS:?Set your signing alias}"
  BT="$ANDROID_HOME/build-tools/35.0.0"
  UNSIGNED="$PWD/app/build/outputs/apk/release/app-release-unsigned.apk"
  OUT="$(mktemp -d)"
  ALIGNED="$UNSIGNED"
  if ! "$BT/zipalign" -c -P 16 4 "$UNSIGNED"; then
    ALIGNED="$OUT/app-release-aligned.apk"
    "$BT/zipalign" -P 16 4 "$UNSIGNED" "$ALIGNED"
    "$BT/zipalign" -c -P 16 4 "$ALIGNED"
  fi
  APK="$OUT/OfflinePresenterScreen-1.0.1.apk"
  "$BT/apksigner" sign \
    --ks "$PRESENTER_KEYSTORE" \
    --ks-type PKCS12 --ks-key-alias "$PRESENTER_KEY_ALIAS" --out "$APK" "$ALIGNED"
  "$BT/apksigner" verify --verbose --print-certs "$APK"
  sha256sum "$APK"
)
```

Confirm that the APK has one signer and that the printed signing-certificate SHA-256 matches the fingerprint you recorded independently from your keystore. Publish the APK's separate SHA-256 from `sha256sum` in the release notes.

## Implementation

- `MainActivity`, `PresenterViewModel`, `ui/SetupScreen`, `ui/PresenterScreen`: single-activity Compose UI and immutable state.
- `DeckStore`: streamed/fsynced unique private PDFs, serialized position/import operations, AndroidX `AtomicFile` metadata, and startup orphan cleanup. The pinned AndroidX implementation uses new-file-then-rename on API 26 too; Android 8's framework implementation can silently overwrite metadata after a failed backup rename. A remaining `.new` file detects an unsuccessful final rename without a fallible post-commit read/rollback.
- `PdfValidationService`: nonexported isolated one-validation process, receiving only a read-only descriptor. This addresses an observed Android 8 platform bug: a rejected PDF can poison subsequent renderer opens in the same process. Fresh threads did not fix it. The isolated process exits when unbound.
- `PdfPageRenderer`: serialized native page ownership, aspect-fit ARGB rendering, at most three cached neighboring pages, maximum 2,000,000 pixels per bitmap, and no recycling of published bitmaps.
- Render requests are conflated; current renders first, next second, previous third. Results publish only if document/page/size generation remains current. A native operation finishes before obsolete output is discarded.
- `TalkTimer`: pure monotonic arithmetic and display formatting. `SavedStateHandle` contains only small session fields, never bitmaps/descriptors/URIs.

## Timing, privacy, and recovery

- Timing uses `SystemClock.elapsedRealtime()`, including time backgrounded or locked, not wall-clock time or tick counts.
- Rotation keeps the session. Same-boot Android saved-state restoration can recover the selected slide and running timer after system process death.
- A fresh launch opens setup with retained PDF/page/duration. Do not rely on timer continuation after force-stop, reboot, task dismissal, or lost Android saved state.
- A changed/unreadable boot count, invalid monotonic origin, or different retained PDF rejects timer restoration.
- Presenter mode keeps the screen awake, including while paused. Setup clears the flag; Android handles background screen sleep normally.
- No Internet, broad-storage, notification, or wake-lock permission. App backup is disabled. Slides remain in app-private storage.
- Use only trusted personal PDFs. Import copies the selected PDF without a byte cap, so a large file can exhaust free storage. Only the first page is validated in an isolated process. Later pages render in the main app process and can still fail; successful import is not a safety guarantee.

## License

Original project code is licensed under the [MIT License](../LICENSE).
The Gradle wrapper is distributed under its [upstream license](../gradle/wrapper/LICENSE).
The APK carries project and third-party license and notice texts.

## References

- [Platform PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer)
- [Document picker](https://developer.android.com/training/data-storage/shared/documents-files)
- [Saving UI state](https://developer.android.com/topic/libraries/architecture/saving-states)
- [Monotonic SystemClock](https://developer.android.com/reference/android/os/SystemClock)
- [Screen-on flag](https://developer.android.com/develop/background-work/background-tasks/awake/screen-on)
- [Android 8 native PdfUtils error handling](https://android.googlesource.com/platform/frameworks/base/+/android-8.0.0_r1/core/jni/android/graphics/pdf/PdfUtils.cpp)
- [AndroidX AtomicFile](https://developer.android.com/reference/androidx/core/util/AtomicFile)
