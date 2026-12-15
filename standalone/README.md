# CarAsistant Standalone — HyperOS

Independent, unrooted CarAsistant implementation track. AARE (prototux/AARE) is the protocol and architecture reference.

## Product requirements
- Connect to a compatible Android Auto receiver over USB without Google's Android Auto app or Google Play Services.
- Run as a normal Android app: no root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden API bypass or system hooks.
- Preserve normal banking-app use on the phone. No bank-app inspection, modification, overlay, automation or arbitrary phone-screen mirroring.
- Use real MediaSession data and public Android APIs.
- Existing `v10-source/` remains untouched.

## Architecture target
- `:aap`: pure JVM AAP protocol, TLS, framing, channels and protocol tests.
- `:transport-usb`: Android USB accessory permission, stream lifecycle and reconnect.
- `:projection`: video, touch, keys and display negotiation.
- `:media`: real MediaSession and media browser integration.
- `:car-ui`: CarAsistant car dashboard and supported app surfaces.
- `:diagnostics`: redacted exportable USB/AAP/receiver logs.
- `:app`: setup, foreground service and module composition.

The AARE `:aap` pure-JVM protocol module is now included as a pinned GPL-3.0-or-later Git submodule. The new `:transport-usb` Android library provides an explicit-open AOA byte transport. The app build compiles both modules; it does not yet start an AAP session or project video/audio.

## Build
Requires JDK 17 and Android SDK Platform 36.
From this directory run `gradle --no-daemon testDebugUnitTest assembleDebug`.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds this project on pushes to `feature/carassistant-standalone-hyperos` and uploads the debug APK.

## AARE and licensing
AARE is GPL-3.0. Its implementation code must not be copied, linked or adapted into a distributed CarAsistant build until the project licensing decision and GPL compliance are settled. If integrated, preserve copyright/license/NOTICE and provide corresponding source as required. Otherwise use it as an architecture and behavioral reference with independently authored code. Never extract, bundle, redistribute or bypass private Google/OEM credentials. A factory receiver may reject a self-signed certificate.

## Banking and integrity boundary
Banking apps remain ordinary apps on the phone and are not touched by CarAsistant. No root, bootloader modification, Verified Boot changes, Play Integrity spoofing, package/signature changes or hidden API bypass. The product will not project protected banking screens onto the head unit. Individual banks and ROM vendors still control their own compatibility policies; no app can guarantee every bank's behavior.

## Device validation
Primary phone: Xiaomi 22081212C, Android 15 / China HyperOS. First receiver: Honda BR-V OEM head unit. Receiver-specific behavior must remain outside the generic AAP core. A USB accessory detection/permission result is not proof of an AAP handshake or working projection.

See `AAP_IMPLEMENTATION_PLAN.md` for gated milestones and non-regression requirements.
