# CarAsistant Standalone — AARE-based implementation plan

## Product contract

Target device: Xiaomi 22081212C, Android 15 / China HyperOS. Target receiver: Honda BR-V OEM head unit, USB port that advertises Android Auto/CarPlay.

The finished app must:
- Connect as the Android Auto phone-side AAP implementation without installing Google's Android Auto app or Google Play Services.
- Work as an ordinary, unrooted Android app: no root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden API bypass, system hooks, bootloader changes or integrity spoofing.
- Leave the Android OS security state and other installed apps untouched.
- Preserve ordinary local use of banking apps. CarAsistant must not inspect, hook, repackage, overlay, automate or modify banking apps.
- Project CarAsistant's own driving-oriented UI and supported car-app/media/navigation surfaces. It must not promise arbitrary phone-screen mirroring or projection of banking apps.
- Use public Android APIs and real MediaSession instances; no fake media session, silent-media/MP4 fallback or forced audio focus.
- Keep the AAP core receiver-agnostic; Honda-specific compatibility belongs in a tested receiver profile, not protocol core.

## AARE reference architecture

Use AARE's separation of concerns as the implementation model:
1. `:aap`: pure JVM protocol core — framing/reassembly, TLS session, service discovery, control and channel lifecycle, protobuf messages, bounded parsing and protocol tests.
2. `:transport-usb`: Android USB accessory discovery, permission, open/close, stream I/O, attach/detach and reconnect lifecycle. Keep transport replaceable for desktop/simulated testing.
3. `:projection`: virtual display/video encoder, flow control, touch/key/rotary input and display configuration.
4. `:media`: MediaSession observation/control and media browser integration using public Android APIs.
5. `:car-ui`: CarAsistant launcher/dashboard and supported driving UI.
6. `:diagnostics`: redacted, exportable USB/AAP/receiver diagnostics.
7. `:app`: setup, permissions, foreground connection service and module composition.

The current Stage 2.3 USB diagnostics are a temporary validation screen, not the final architecture. Refactor them behind `:transport-usb` and `:diagnostics`; do not let Activity own protocol or transport state.

## AARE reuse and licensing gate

AARE (prototux/AARE) is GPL-3.0. Its AAP module is Kotlin/JVM and uses protobuf/coroutines; its USB and projection implementations are Android-side modules. The project owner approved GPL-3.0-or-later integration on 2026-12-15. The upstream AARE repository is pinned as a Git submodule; the pure-JVM `:aap` module is built into Standalone, and the USB transport adapter is derived from AARE with its provenance recorded. Preserve all copyright, license and NOTICE files. CarAsistant Standalone is distributed under GPL-3.0-or-later. Do not silently import GPL code into a differently licensed product.

Do not extract, embed, redistribute or bypass Google/OEM private credentials. Support a user-approved certificate/key only when the user is legally entitled to use it. Offer the receiver's certificate fingerprint and explicit trust/change prompts. A factory receiver may reject a self-signed client certificate; that is a compatibility gate, not something to bypass.

## Banking-app and device-integrity boundary

- No root or privileged access is required by the product contract.
- No changes to bootloader, verified boot, SELinux, Play Integrity, package signatures or banking-app configuration.
- Banking apps remain installed and usable normally on the phone, subject to the phone ROM and each bank's own policies.
- The app will not project protected banking screens to the car. Generic phone-screen mirroring is out of scope for the no-root driving product.
- Do not claim that any software can guarantee every bank app will work: the bank and device vendor control their own compatibility checks.

## Gated implementation milestones

1. **Architecture extraction:** modular Gradle project, interfaces, lifecycle ownership, dependency/license inventory and CI.
2. **USB transport:** explicit user-started open/close probe, descriptor ownership, safe release, event-driven reconnect and exportable diagnostics.
3. **AAP core:** framing, bounded fragment reassembly, TLS, certificate trust, version negotiation, service discovery and simulated-head-unit tests.
4. **First receiver handshake:** prove USB AOA and AAP handshake against a desktop head unit, then test Honda BR-V parked. A USB accessory permission grant is not an AAP session.
5. **Projection:** H.264 video, input channel, display negotiation, audio and long-session recovery.
6. **CarAsistant product layer:** media, supported navigation/car apps, voice UX, dashboard and optional WYN integration.
7. **Real-device validation:** Xiaomi HyperOS background/reconnect, banking-app regression smoke test on phone, Honda BR-V receiver compatibility and extended sessions.

## Receiver compatibility risks

- A shared USB port marked Android Auto/CarPlay does not mean CarPlay protocol is supported by AAP. This project targets Android Auto Projection Protocol, not Apple's separate CarPlay protocol.
- AARE reports mixed real-car compatibility; factory head units may require a specific phone certificate or vendor behavior.
- Do not assume the Honda BR-V receiver accepts a self-signed certificate or behaves like another Honda model.
- AOA accessory enumeration, USB permission and an open USB stream are separate milestones; none alone proves AAP handshake or projection.

## Non-regression boundaries

- Do not modify the existing `v10-source/` Android Auto/LSPosed project.
- Keep the standalone app independent and unrooted.
- No banking-app inspection, hooks, overlays, repackaging or automation.
- No Google/OEM private-key extraction or redistribution.
- No fake MediaSession, silent-media/MP4 fallback or forced audio focus.
- Do not claim completion until projection is verified on the user's real Xiaomi and Honda BR-V hardware.
