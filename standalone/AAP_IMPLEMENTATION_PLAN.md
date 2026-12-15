# CarAsistant Standalone — AAP implementation plan

## User outcome
A Xiaomi phone on HyperOS China, without Google's Android Auto app or Google Play Services, should be able to initiate a wired Android Auto Projection (AAP) session with a compatible receiver and display the CarAsistant interface.

This is a compatibility target, not a guarantee for every USB port marketed as Android Auto/CarPlay. Android Auto and Apple CarPlay are separate protocols. This plan implements AAP first; it does not claim CarPlay support.

## Technical route
- Use Android's public USB APIs to identify the actual USB role and accessory lifecycle.
- Evaluate AARE (prototux/AARE) as the proven phone-side AAP protocol implementation/reference. AARE is GPL-3.0-or-later and does not require Google Play Services.
- Before copying or linking AARE code, preserve GPL-3.0-or-later notices and make the complete corresponding source available for distributed derivatives. Do not mix incompatible proprietary dependencies.
- Keep the CarAsistant product layer separate: startup/status, media integration, voice UX, display UI, settings and receiver diagnostics.
- Do not extract, bundle, redistribute or bypass Google/OEM private certificates. Only use a certificate path that is legally available and explicitly user-approved. A receiver may reject a self-signed certificate.

## Gated milestones
1. Stage 2.3: passive persistent USB diagnostics. Record both UsbAccessory and UsbDevice views, broadcasts, timestamps and exportable report. No stream is opened.
2. Stage 2.4: explicit user-triggered open/close transport probe. Verify the descriptor is opened and released safely; no AAP payloads yet.
3. Stage 3: AAP handshake and TLS with explicit certificate trust UI; fail safely when receiver rejects the client certificate.
4. Stage 4: video projection and touch/input channel, then reconnect and long-session tests.
5. Stage 5: CarAsistant UI, MediaSession, audio routing and voice integration.
6. Stage 6: receiver compatibility matrix, including the user's Honda BR-V OEM head unit.

## Receiver compatibility risks
- A USB port that supports Apple CarPlay is not automatically an AAP receiver.
- Factory head units may enforce Android Auto's certificate and reject a self-signed certificate.
- Some receivers require Bluetooth bootstrap or have vendor-specific AAP framing/USB transfer behavior.
- A successful USB accessory enumeration or permission grant is not proof of AAP handshake or video projection.

## Non-regression boundaries
- Do not modify the existing v10-source Android Auto/LSPosed project.
- No root, LSPosed, Shizuku, system hooks, hidden API bypass or privileged permissions.
- No fake MediaSession, silent-media/MP4 fallback or forced audio focus.
- Keep the receiver adapter generic; do not hard-code Honda-specific behavior into the core.
