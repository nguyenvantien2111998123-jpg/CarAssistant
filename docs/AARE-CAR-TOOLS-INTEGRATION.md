# AARE-inspired Car Tools integration

This branch is based on the stable CarAsistant V10 baseline at commit
`a810496ba510b49e6af4ed7e9baa4b4fcdedc5b1`.

## Included in this test build

- Adds `CarAssistantTools`, an allow-listed function-calling style tool registry inspired by AARE's Car Tools.
- Exposes tools for app launch, Home, app picker, pane expansion and navigation/music/video/TV task launch.
- Exposes real MediaSession operations: play, pause, toggle, next, previous, seek forward/backward and media status.
- Routes Vietnamese voice commands to the same MediaSession bridge already used by CarAsistant.
- Adds unit coverage for the new Vietnamese media command phrases.

## Safety boundaries

- Does not add AARE's AAP host or USB accessory transport.
- Does not register another AudioPolicy or create another MediaSession.
- Does not change MediaSession source priority, checkpoint/restore policy, steering hook installation,
  WYN accessibility, display projection or root-shell lifecycle.
- Media actions target the existing selected real media session only.

## Test phrases

- "Tạm dừng nhạc"
- "Tiếp tục phát"
- "Phát hoặc tạm dừng"
- "Chuyển bài tiếp"
- "Bài trước"
- "Tua tới"
- "Tua lùi"
- "Đang phát bài gì"

## Build

GitHub Actions runs unit tests and creates one debug APK. The APK is labelled with the exact
source commit and accompanied by SHA-256 and build identity files.
