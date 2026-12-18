# CarAsistant Standalone — HyperOS

CarAsistant Standalone is the independent phone-side Android Auto projection app for Xiaomi China HyperOS. It is built from the complete AARE phone-side application and protocol core, not from the earlier USB/AAP diagnostic-only prototype.

## Target device and product boundaries

- Primary phone: Xiaomi 22081212C, Android 15 / China HyperOS.
- First receiver: Honda BR-V factory head unit, USB Android Auto.
- The phone does not need Google's Android Auto app or Google Play Services.
- Normal operation does not require root, Magisk, LSPosed/Xposed, Shizuku, a privileged install, hidden-API bypass, or system hooks.
- Banking apps are not inspected, hooked, overlaid, automated, repackaged, or modified. Protected banking screens are not projected to the car.
- AARE's optional privileged/Shizuku code is not part of the required connection path; use the standard Android permissions and screen-capture audio path. Do not install or start Shizuku for the Standalone test.
- The old diagnostic prototype under app/ and transport-usb/ is no longer the runtime. The actual app is built from the pinned AARE :app and :aap modules.

## What is now included in the runtime

- AAP protocol framing, TLS, service discovery and channel lifecycle from the pinned AARE source.
- USB accessory transport and reconnect handling from AARE.
- Negotiated head-unit display and H.264 projection pipeline.
- Car UI/dashboard, touch and key/rotary input routing.
- Media browser and real Android MediaSession integration.
- Supported navigation/car-app surfaces, notifications and voice/TTS integration.
- AARE's upstream Vietnamese translations, with CarAsistant app branding.

These are integrated source capabilities; they are not yet certified on the user's Honda BR-V. Factory head units may reject a self-signed phone certificate. That compatibility gate must be tested on the actual receiver before calling the product usable.

## Build

Requires JDK 21, Android SDK Platform 37 and Gradle 9.9.3.

    git submodule update --init --recursive
    ./prepare-aare.sh
    gradle --no-daemon :aap:test :app:testDebugUnitTest
    gradle --no-daemon :app:assembleDebug

APK: aare/app/build/outputs/apk/debug/app-debug.apk.

GitHub Actions runs the same protocol tests and app tests, builds the debug APK, verifies its package ID and label, and uploads the APK with SHA-256 and build metadata.

## Current release gate

1. Build and unit tests pass.
2. Install on Xiaomi 22081212C and grant only the normal Android permissions used by the selected features.
3. Connect to the Honda BR-V USB port; record whether AOA is enumerated and whether the receiver accepts the AAP/TLS identity.
4. Verify video projection, touch, steering/media keys and media audio independently.
5. Verify reconnect after USB detach/reattach and a 30–60 minute drive session.
6. Confirm the banking apps remain unmodified and usable on the phone.

A successful build, USB permission prompt, or AAP unit test is not proof of a successful Honda projection session.

## AARE and licensing

CarAsistant Standalone uses AARE, pinned as a Git submodule at commit 56ffb5228e74669c5a6aa51c421969c898c54571. Upstream copyright, GPL-3.0-or-later license and notices are preserved. The preparation script changes only the Android application ID, version metadata, update-check default and app branding in the checked-out submodule before building. It does not alter the upstream protocol implementation.

Do not extract, embed, redistribute or bypass private Google/OEM credentials. Receiver certificates are handled by AARE's explicit trust flow. A factory receiver may reject a self-signed identity; do not bypass that gate.
