# CarAsistant Standalone — HyperOS

Independent, unrooted CarAsistant implementation for phones without Google's Android Auto app or Google Play Services.

## Product requirements
- AAP phone-side implementation based on AARE, connecting to compatible Android Auto receivers over USB.
- No root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden API bypass, system hooks or integrity spoofing.
- Preserve ordinary banking-app use on the phone. No bank-app inspection, modification, overlays, automation or arbitrary phone-screen mirroring.
- Real Android MediaSession integration; no fake session, silent-media/MP4 fallback or forced audio focus.
- Existing `v10-source/` Android Auto/LSPosed project remains untouched.

## Implemented in test build 0.3.4
- AARE source pinned as a Git submodule at commit `56ffb5228e74669c5a6aa51c421969c898c54571`.
- AARE's pure-JVM `:aap` module built in an isolated Gradle build from the pinned submodule. Its protocol unit tests passed in GitHub Actions run #58.
- `:transport-usb` Java adapter for explicit Android Open Accessory stream open/close.
- User-started foreground AAP handshake probe; it does not open projection channels yet.
- Local self-signed phone identity, with the private key encrypted using Android Keystore.
- Receiver certificate pinning with an explicit fingerprint confirmation step; no automatic trust-on-first-use and no Google/OEM credential extraction.
- In-app USB and AAP diagnostic log export.

## Not implemented yet
- AAP projection video, audio, touch/key input and head-unit display negotiation.
- CarAsistant car dashboard/launcher projection.
- Media and navigation channel integration, reconnect automation and WYN integration.
- Real-device validation with the Xiaomi 22081212C and Honda BR-V.

A successful APK build or AAP unit test does not prove that the Honda head unit accepts the self-signed identity or that projection works. These gates require testing on the actual phone and receiver.

## Architecture target
- `:aap`: pure JVM AAP framing, TLS, service discovery, channels and protocol tests.
- `:transport-usb`: Android USB accessory permission, stream lifecycle and reconnect.
- `:projection`: video, touch, keys and display negotiation.
- `:media`: real MediaSession and media browser integration.
- `:car-ui`: CarAsistant car dashboard and supported app surfaces.
- `:diagnostics`: redacted exportable USB/AAP/receiver logs.
- `:app`: setup, foreground connection service and module composition.

## Build
Requires JDK 21, Android SDK Platform 36 and Gradle 9.9.3.
From this directory:
```sh
gradle --no-daemon testDebugUnitTest assembleDebug
```
AAP protocol tests:
```sh
gradle --no-daemon -p aap-build test
```
Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds and uploads the debug APK on pushes to `feature/carassistant-standalone-hyperos`.

## AARE and licensing
CarAsistant Standalone is distributed under GPL-3.0-or-later following the project owner's approval. AARE source and notices are preserved in the submodule and `THIRD_PARTY_NOTICES.md`. Do not remove upstream copyright/license notices. The AAP implementation does not extract, bundle, redistribute or bypass private Google/OEM credentials. A factory receiver may reject a self-signed phone certificate.

## Banking and integrity boundary
Banking apps remain ordinary apps on the phone and are not touched by CarAsistant. No root, bootloader modification, Verified Boot changes, Play Integrity spoofing, package/signature changes or hidden API bypass. CarAsistant will not project protected banking screens onto the head unit. Individual banks and ROM vendors control their own compatibility policies; no app can guarantee every bank's behavior.

## Device validation
Primary phone: Xiaomi 22081212C, Android 15 / China HyperOS. First receiver: Honda BR-V OEM head unit. Receiver-specific behavior must remain outside the generic AAP core.
See `AAP_IMPLEMENTATION_PLAN.md` for gated milestones and non-regression requirements.
