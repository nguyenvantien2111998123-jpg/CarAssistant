# CarAsistant Standalone — HyperOS

Independent Android application track for the Universal CarAsistant Platform.

## Non-regression boundary
- Existing `v10-source/` Android Auto / LSPosed project is not modified.
- Package: `com.carassistant.standalone` (debug application ID adds `.debug`).
- No root, Xposed/LSPosed, Shizuku, installer spoofing, system hooks, banking-app inspection, or overlay permission.
- Stage 1 is a phone-side foundation/status screen; it does not claim to connect to a vehicle.

## Build
Requires JDK 17 and Android SDK Platform 36.
From this directory run `gradle --no-daemon testDebugUnitTest assembleDebug`.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds this project on pushes to `feature/carassistant-standalone-hyperos` and uploads the debug APK.

## Staged implementation
1. Foundation and CI build (current).
2. Read-only USB accessory probe on the phone; then isolated AAP transport/TLS compatibility tests.
3. Projection video and touch channel, only after transport and certificate gates pass.
4. MediaSession observation/control via public Android APIs.
5. User-triggered voice assistant.
6. Car display UI and optional WYN integration.
7. HyperOS background/reconnect testing and receiver compatibility matrix.

## AAP and licensing gate
AARE is a candidate for protocol research, not yet an integrated dependency. Before importing code, review GPL-3.0 obligations, dependencies, security model, certificate handling, and Android SDK compatibility. Do not extract, redistribute, or bypass private Google/OEM credentials. A receiver requiring a Google-issued certificate may reject a self-signed client certificate.

## Device validation
First phone-side validation target: Xiaomi HyperOS. Honda BR-V is the first receiver test only; the architecture must not hard-code that vehicle.


## CI note
The build workflow uses the Android SDK preinstalled on the GitHub-hosted runner and installs only the required SDK platform/build-tools packages. This avoids the obsolete `tools` package lookup from the previous SDK setup action.


Stage 1 compile fix: explicitly enable generated BuildConfig in the Android application module.


## Stage 2 USB probe
The current Stage 2 probe only calls Android's public `UsbManager.getAccessoryList()` after the user taps **Check USB accessory**. It displays accessory manufacturer/model/version when Android exposes one. It does not open the accessory, claim USB ownership, register an attach intent filter, start AAP, or interfere with Android Auto. A result of "none exposed" is inconclusive and must not be treated as a failed cable or head unit.

AAP integration gate: AARE is GPL-3.0. Its code is being reviewed as a protocol/compatibility reference only; no AARE source or binary is bundled in this project at this stage. Any direct code integration requires an explicit licensing decision and full compliance review. No private Google/OEM keys will be extracted, embedded, or redistributed.
