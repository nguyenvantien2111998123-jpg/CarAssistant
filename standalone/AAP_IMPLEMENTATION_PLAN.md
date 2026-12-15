# CarAsistant Standalone — AARE-based implementation plan

## Product contract

Target phone: Xiaomi 22081212C, Android 15 / China HyperOS. First receiver: Honda BR-V OEM head unit over USB.

The finished app must:
- Implement the Android Auto phone-side AAP protocol without installing Google's Android Auto app or Google Play Services.
- Run as an ordinary unrooted Android app: no root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden API bypass, system hooks, bootloader changes or integrity spoofing.
- Leave Android OS security state and other installed apps untouched.
- Preserve ordinary local use of banking apps. CarAsistant must not inspect, hook, repackage, overlay, automate or modify banking apps.
- Project CarAsistant's own driving-oriented UI and supported car-app/media/navigation surfaces. Arbitrary phone-screen mirroring and projection of banking apps are out of scope.
- Use public Android APIs and real MediaSession instances; no fake session, silent-media/MP4 fallback or forced audio focus.
- Keep AAP core receiver-agnostic; Honda-specific compatibility belongs in a tested receiver profile, not protocol core.

## AARE reuse and licensing

The project owner approved GPL-3.0-or-later integration on 2026-12-15. AARE is pinned as a Git submodule at `56ffb5228e74669c5a6aa51c421969c898c54571`. The isolated `:aap` build compiles the upstream pure-JVM AAP sources and protocol tests. The Android app/USB adapters are Java and use AAP public APIs. Preserve upstream copyright, license and NOTICE files. CarAsistant Standalone is distributed under GPL-3.0-or-later.

Do not extract, embed, redistribute or bypass Google/OEM private credentials. The phone generates its own self-signed identity, protected at rest by Android Keystore. Receiver certificates are pinned only after explicit user confirmation. A factory head unit may reject a self-signed client certificate; that is a compatibility gate, not something to bypass.

## Current implementation status — build 0.3.4

Completed in source:
1. Pinned AARE source and isolated pure-JVM AAP module.
2. AAP protocol unit tests pass in GitHub Actions.
3. Explicit-open USB AOA transport adapter with descriptor ownership and idempotent close.
4. User-started foreground AAP handshake probe.
5. Local phone identity with AES-GCM encryption under an Android Keystore key.
6. Receiver certificate pin storage and explicit fingerprint confirmation.
7. In-app USB/AAP diagnostic export.

Not yet completed or validated:
- No AAP video/audio/input channels are opened by the probe.
- No CarAsistant UI is projected to the head unit yet.
- No real Xiaomi/BR-V handshake has been confirmed.
- No long-session, reconnect or HyperOS background validation has been performed.

## AARE reference architecture

1. `:aap`: pure JVM protocol core — framing/reassembly, TLS session, service discovery, control/channel lifecycle, protobuf messages and protocol tests.
2. `:transport-usb`: Android USB accessory discovery, permission, open/close, stream I/O, attach/detach and reconnect lifecycle.
3. `:projection`: virtual display/video encoder, flow control, touch/key/rotary input and display configuration.
4. `:media`: MediaSession observation/control and media browser integration using public Android APIs.
5. `:car-ui`: CarAsistant launcher/dashboard and supported driving UI.
6. `:diagnostics`: redacted, exportable USB/AAP/receiver diagnostics.
7. `:app`: setup, permissions, foreground connection service and module composition.

## Gated next milestones

1. **Receiver handshake:** install build 0.3.4 on Xiaomi, connect to BR-V, start the AAP handshake probe, capture USB/AAP diagnostics. Confirm whether the receiver accepts the locally generated phone certificate.
2. **Service discovery/channels:** implement only receiver-advertised channels required for projection; keep negotiation version-aware.
3. **Projection video:** head-unit display negotiation, H.264 encoder and video channel with flow control.
4. **Input/audio:** touch/key/rotary input and audio channels, each separately testable.
5. **CarAsistant UI:** project the app's own dashboard and supported surfaces; do not mirror arbitrary protected phone apps.
6. **Media/navigation:** public MediaSession integration and supported navigation surfaces.
7. **Reliability:** USB detach/reattach, HyperOS background behavior, reconnect and extended real-car sessions.
8. **Regression:** verify banking apps remain unmodified and usable on the phone, subject to each bank's and ROM's own policies.

## Banking-app and device-integrity boundary

- No root or privileged access is required by the product contract.
- No changes to bootloader, Verified Boot, SELinux, Play Integrity, package signatures or banking-app configuration.
- Banking apps remain installed and usable normally on the phone; the app does not touch them.
- The app will not project protected banking screens to the car.
- Do not promise every bank app will work on every ROM. The bank and device vendor control their own compatibility checks, and a China ROM may have independent Google-services limitations.

## Receiver compatibility risks

- A shared USB port marked Android Auto/CarPlay does not mean CarPlay protocol is supported by AAP. This project targets Android Auto Projection Protocol, not Apple's separate CarPlay protocol.
- AARE reports mixed real-car compatibility; factory head units may require a specific phone certificate or vendor behavior.
- Do not assume Honda BR-V accepts a self-signed certificate or behaves like another Honda model.
- AOA accessory enumeration, USB permission and an open USB stream are separate milestones; none alone proves AAP handshake or projection.

## Non-regression boundaries

- Do not modify existing `v10-source/` Android Auto/LSPosed project.
- Keep Standalone independent and unrooted.
- No banking-app inspection, hooks, overlays, repackaging or automation.
- No Google/OEM private-key extraction or redistribution.
- No fake MediaSession, silent-media/MP4 fallback or forced audio focus.
- Do not claim completion until projection is verified on the user's real Xiaomi and Honda BR-V hardware.
