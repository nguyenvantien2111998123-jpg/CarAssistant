# CarAsistant Standalone — AARE implementation plan

## Product contract

Target phone: Redmi K50 Ultra / Xiaomi 22081212C, Android 15 / China HyperOS. First receiver: Honda BR-V factory head unit over USB.

The app must run as an ordinary unrooted app: no root, Magisk, LSPosed/Xposed, Shizuku, privileged install, hidden API bypass, system hooks, bootloader changes or integrity spoofing. Banking apps must remain unmodified and usable locally. Keep phone-screen mirroring disabled; no banking screen is projected.

## AARE source and licensing

GPL-3.0-or-later integration was approved on 2026-12-15. The full upstream AARE `:app` and `:aap` modules are the runtime; the old USB diagnostic prototype is not included in the runtime build. AARE is pinned at `d5236144d34473a7008deed94bc7c69159aaae68` (2026-12-22). The 64 commits after the previous pin include changes to USB activity handling, audio-capture consent, video codec setup, dashboard, media and notification behavior. The CI workflow tests the updated upstream source before packaging.

## Integration milestone 0.4.3 — first full-AARE build

Included:
1. Complete phone-side AAP protocol, TLS and receiver authentication.
2. USB AOA transport and reconnect lifecycle.
3. Negotiated display, H.264 projection and input routing.
4. Car UI/dashboard and supported Car App Library surfaces.
5. Real MediaSession/media browser and unrooted playback-capture audio fallback.
6. Vietnamese locale and CarAsistant branding.
7. No Shizuku/root setup in the intended user workflow; root controls are removed from the phone UI.
8. Certificate download/update entry points are disabled. The build does not download or package Google's Android Auto private key.

## Hardware validation still required

- BR-V USB AOA enumeration and stable accessory lifecycle.
- Receiver acceptance of the generated self-signed phone certificate.
- AAP service discovery and video focus.
- H.264 picture, touch and steering keys.
- MediaSession control and eligible playback audio from YouTube/Zing.
- HyperOS background survival, reconnect and 30–60 minute session stability.
- Banking apps remain untouched and usable on the phone.

## Security and compatibility limits

- Do not extract, bundle, redistribute or bypass Google/OEM private credentials. The upstream certificate downloader fetches a Google Android Auto private key from a third-party mirror and is explicitly disabled in the CarAsistant build; use the locally generated self-signed identity first. If the head unit refuses it, report that result rather than bypassing authentication.
- Do not start Shizuku or root helpers. The supported unrooted audio path is Android's explicit screen-capture playback consent and is limited by each source app's capture policy.
- Keep the AARE **Phone screen** option off. Native supported car-app/media interfaces are the projection target.
- Google-only car interfaces and signature-protected app features remain unavailable without privileged modifications. No promise is made that Google Maps/Waze will render as native apps.
- Android Auto Projection Protocol is not Apple CarPlay.

## HyperOS operating guidance

Enable CarAsistant background autostart, set its per-app battery mode to No restrictions and lock it in Recents. Start with wired USB only; do not enable wireless until wired AAP passes. Grant only permissions for features actually used.

See `REDMI_K50_ULTRA_SETUP_VI.md` for the detailed test procedure.
