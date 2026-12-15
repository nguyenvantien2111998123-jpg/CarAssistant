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
2. Isolated AAP protocol spike; validate USB/TLS/certificate behavior.
3. Projection video and touch channel.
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
