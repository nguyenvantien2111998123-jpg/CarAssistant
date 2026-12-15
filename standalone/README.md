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


## Stage 2.1 — USB permission probe (no transport open)
- The app enumerates the currently exposed `UsbAccessory` using `UsbManager.getAccessoryList()`.
- It checks this app's permission with `UsbManager.hasPermission(accessory)`.
- Only after the user explicitly taps **Request USB access permission** does it call `UsbManager.requestPermission()`; Android presents its permission decision when needed.
- The result is received by a package-scoped, dynamically registered, non-exported receiver. On Android 12+ the result PendingIntent is mutable because Android adds the accessory and permission-result extras.
- The app deliberately does **not** call `openAccessory()`, create streams, claim the accessory, or start AAP. Permission is temporary and applies only until that accessory disconnects.
- This is a permission/lifecycle validation step, not proof of AAP framing, TLS, certificate acceptance, or projection compatibility.
- Test with Android Auto stopped/disconnected first where practical. If the phone is actively projecting Android Auto, do not request permission during normal driving; this test does not need to interrupt an active session.


### Stage 2.1.1 UI correction
The USB accessory status now uses actual newline characters for readable multi-line output. No USB transport behavior changed.


## Stage 2.2 — USB accessory lifecycle diagnostics
- The app refreshes the read-only accessory snapshot whenever its activity returns to the foreground.
- It listens while the activity is started for Android USB accessory attached/detached broadcasts and records the latest event time.
- The diagnostic remains passive: it does not claim the accessory, call `openAccessory()`, or interrupt Android Auto.
- A missing accessory snapshot means only that Android is not exposing an AOA accessory to this app at that instant. It is not proof of a faulty cable, receiver, or USB port.
- HyperOS China compatibility must be measured on the target device. This stage collects state transitions before transport implementation; it does not claim to solve Google Android Auto availability or establish an AAP session.
- Next gate: confirm attach/detach and foreground-refresh behavior over repeated vehicle connection cycles. Only then implement a separately gated, user-started AOA open/close test and verify stream ownership/release. AAP framing and TLS remain later independent gates.


## Stage 2.3 — persistent USB state diagnostics
- Samples USB state every 2 seconds only while the diagnostic activity is in the foreground; it does not run a background polling service.
- Records state changes and USB accessory/device attach-detach broadcasts with timestamps in app-private preferences. The log is bounded to the latest 24 KB.
- Captures both AOA accessory enumeration (getAccessoryList) and USB Host device enumeration (getDeviceList), including permission state and VID/PID/class where available.
- Adds an in-app Export USB diagnostic log action using Android's share sheet. No storage permission or ADB/logcat is needed.
- Still does not open a USB stream, claim an interface, send AOA/AAP messages, or interrupt the receiver.
- AOA accessory mode and USB Host device mode are distinct Android USB roles. An empty list in one API must not be interpreted as proof that the cable is physically disconnected.
