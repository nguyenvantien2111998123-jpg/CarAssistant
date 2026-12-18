# CarAsistant Standalone — AARE-based implementation plan

## Product contract

Target phone: Xiaomi 22081212C, Android 15 / China HyperOS. First receiver: Honda BR-V factory head unit over USB.

The finished app must:
- Implement the Android Auto phone-side AAP protocol without Google's Android Auto app or Google Play Services on the phone.
- Run as an ordinary unrooted Android app: no root, Magisk, LSPosed/Xposed, Shizuku requirement, privileged install, hidden API bypass, system hooks, bootloader changes or integrity spoofing.
- Leave Android OS security state and other installed apps untouched.
- Preserve ordinary local use of banking apps. CarAsistant must not inspect, hook, repackage, overlay, automate or modify banking apps.
- Project CarAsistant's own driving-oriented UI and supported car-app/media/navigation surfaces. Arbitrary phone-screen mirroring and projection of banking apps are out of scope.
- Use public Android APIs and real MediaSession instances; no fake session, silent-media/MP4 fallback or forced audio focus.
- Keep AAP core receiver-agnostic; Honda-specific compatibility belongs in a tested receiver profile, not protocol core.

## AARE reuse and licensing

The project owner approved GPL-3.0-or-later integration on 2026-12-15. AARE is pinned as a Git submodule at 56ffb5228e74669c5a6aa51c421969c898c54571. The full upstream :app and :aap modules are now the Standalone runtime; the previous minimal app and USB probe are retained only as historical diagnostics and are not included in the Gradle build. Preserve upstream copyright, license and NOTICE files.

The preparation script applies a reproducible branding/build-metadata patch at CI time. It does not modify AAP protocol logic. No Xposed module or desktop head-unit module is included in the Standalone Gradle build.

## Current implementation status — integration milestone 0.4.0

Integrated from AARE source:
1. Complete phone-side AAP protocol and TLS stack.
2. USB AOA transport, receiver trust flow and reconnect lifecycle.
3. Negotiated display configuration, H.264 video projection and flow control.
4. Car UI/dashboard, touch/key/rotary input.
5. Real MediaSession/media browser, audio capture path and supported navigation/car-app surfaces.
6. Vietnamese locale inherited from AARE and CarAsistant Standalone app branding.

Not yet validated on the user's hardware:
- Whether Honda BR-V accepts the locally generated phone identity or requires an official Android Auto certificate.
- Whether the BR-V enumerates as a supported AOA accessory and completes AAP/TLS.
- Real H.264 video, touch, steering keys and audio on this exact head unit.
- HyperOS background survival, USB reconnect and long-session stability.
- Banking-app behavior on this exact China ROM after ordinary app installation.

## Standard, no-root operation

The intended path uses AARE's ordinary Android app mode: AAP over USB, app-owned car UI and Android's normal permissions. Do not install/start Shizuku, grant root, install a privileged module, enable LSPosed, use hidden API bypass, change Verified Boot, or spoof device integrity. For car audio, use the normal Android screen-capture consent path where supported; otherwise audio may use the car's Bluetooth route. Optional upstream privileged features are not part of the required test path.

## Receiver compatibility risks

- USB accessory enumeration, USB permission, an open byte stream, TLS, AAP service discovery and video projection are separate milestones.
- A shared USB port marked Android Auto/CarPlay does not mean CarPlay protocol is supported by AAP. This project targets Android Auto Projection Protocol, not Apple's separate CarPlay protocol.
- AARE reports mixed real-car compatibility; factory head units may require a specific phone certificate or vendor behavior.
- Do not assume Honda BR-V accepts a self-signed client certificate or behaves like another Honda model.
- Do not extract, embed, redistribute or bypass private Google/OEM credentials. Use the explicit certificate trust flow and report receiver rejection honestly.

## Remaining CarAsistant-specific work

1. Establish the baseline AARE projection on the exact Xiaomi/BR-V combination.
2. Set a CarAsistant dashboard preset matching the requested 3/7 split while retaining the upstream editable layout system.
3. Add CarAsistant media/voice behavior using real phone MediaSession data and existing AARE media routing; do not create competing sessions or silent-media fallbacks.
4. Add WYN only after base projection is stable; keep WYN optional and isolated from USB/AAP connection lifecycle.
5. Add a receiver-specific compatibility profile only from logs collected on the real BR-V.
6. Run reconnect, HyperOS background and 30–60 minute stability tests.

## Banking-app and device-integrity boundary

- No root, privileged install, bootloader modification, Verified Boot changes, Play Integrity spoofing, package/signature changes, hidden API bypass, app hooks or overlays.
- Banking apps remain ordinary apps on the phone and are not touched by CarAsistant.
- CarAsistant will not project protected banking screens to the head unit.
- Do not promise every bank app will work on every ROM. The bank and device vendor control their own compatibility checks.

## Non-regression boundaries

- Do not modify existing v10-source/ Android Auto/LSPosed project.
- Keep Standalone independent and unrooted.
- No banking-app inspection, hooks, overlays, repackaging or automation.
- No Google/OEM private-key extraction or redistribution.
- No fake MediaSession, silent-media/MP4 fallback or forced audio focus.
- Do not claim completion until projection is verified on the user's real Xiaomi and Honda BR-V hardware.
