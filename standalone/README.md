# CarAsistant Standalone — HyperOS

CarAsistant Standalone is the independent phone-side Android Auto Projection app for Xiaomi China HyperOS. The runtime is the complete AARE phone-side application and AAP protocol core.

## Target and boundaries

- Phone: Redmi K50 Ultra / Xiaomi 22081212C, Android 15 / China HyperOS.
- First receiver: Honda BR-V factory head unit, wired USB Android Auto.
- No Google Android Auto app or Google Play Services is required on the phone.
- Normal operation uses an ordinary app install: no root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden-API bypass, system hooks or integrity spoofing.
- Banking apps are not hooked, modified, automated or repackaged. Keep AARE's **Phone screen** option off; do not mirror banking screens to the car.
- Optional Shizuku/root audio methods are not part of the test path. Use Android's normal screen-capture audio consent where supported; no Shizuku setup is needed.
- The no-elevation build removes the root controls from the phone UI and disables Shizuku/root probing. It preserves AARE’s original Application startup lifecycle; Android per-app language settings replace the custom attachBaseContext override. The older USB diagnostic shell under `standalone/app/` is not the runtime. The build maps `:app` and `:aap` directly to the pinned upstream AARE modules.

## Runtime

- AAP framing, TLS, receiver authentication, service discovery and channel lifecycle.
- USB AOA transport and reconnect handling.
- Negotiated display, H.264 projection, touch and steering/key input.
- Car dashboard, supported Car App Library apps, media browser and real Android MediaSession integration.
- Notification, navigation-notification and voice/TTS surfaces.
- Vietnamese and English are declared as Android per-app languages. On Android 13+, select Vietnamese in Settings > Apps > CarAsistant > Language. The upstream AARE Application lifecycle is preserved; no custom attachBaseContext locale wrapper is injected.

The app is built from AARE commit `d5236144d34473a7008deed94bc7c69159aaae68` (upstream main as of 2026-12-22), pinned as a Git submodule. The 64 upstream commits after the previous pin were reviewed for changes in USB lifecycle, audio capture, video setup and car UI before advancing the pin. The workflow runs AAP and Android app tests before producing the APK.

## Important compatibility limits

1. AARE's self-signed phone identity works only when the receiver accepts it. Some factory head units require an authorized Google/OEM certificate. CarAsistant does not extract, bundle, redistribute or bypass private Google/OEM keys. If the BR-V rejects the phone certificate, stop and save the connection log from Advanced > Connection log. CarAsistant does not download, extract, bundle or import Google/OEM private keys.
2. AARE has no confirmed Honda BR-V result yet. A Honda CR-V report is not a substitute for testing this head unit.
3. On an unrooted phone, car audio uses Android's screen-capture playback path. It captures only eligible app audio; an app may opt out. It does not provide Android Auto's privileged split media/navigation routing, and the phone speaker may continue playing.
4. Apps that require Google's private Android Auto host interface or signature permissions cannot run as native car apps without privileged modifications. Their notifications or supported media controls may still be available.
5. This project implements Android Auto Projection Protocol, not Apple's separate CarPlay protocol.

## Redmi K50 Ultra first-use guide

See [REDMI_K50_ULTRA_SETUP_VI.md](REDMI_K50_ULTRA_SETUP_VI.md) for HyperOS background settings, minimal permissions, USB-first connection and test order.

## Build

Requires JDK 21, Android SDK Platform 37 and Gradle 9.9.3.

```sh
git submodule update --init --recursive
./prepare-aare.sh
gradle --no-daemon :aap:test :app:testDebugUnitTest
gradle --no-daemon :app:assembleDebug
```

APK: `aare/app/build/outputs/apk/debug/app-debug.apk`.

## Release gate

A successful build is not proof of a working car connection. Acceptance requires, on the real Redmi K50 Ultra and Honda BR-V:

1. AOA accessory enumerates and the app opens the USB stream.
2. TLS and AAP authentication complete without certificate refusal.
3. Service discovery completes.
4. Video focus is granted and the car displays H.264 frames.
5. Touch and steering/media keys work.
6. Eligible YouTube/Zing/media audio reaches the car; no fake MediaSession or silent-media fallback is used.
7. USB detach/reattach recovers, followed by a 30–60 minute stability test.
8. Banking apps remain untouched and normally usable on the phone.

AARE is GPL-3.0-or-later. Upstream copyright, license and third-party notices are preserved.
