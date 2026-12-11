# XtraPlus 1.4.19

### New Features
- **New "Low latency (Auto catch-up)" Buffer Preset (Mobile & Android TV)**:
  - Added a ready-to-use **Low latency (Auto catch-up)** preset in *Settings → Player → Buffer* (right below *Default*) that automatically keeps you closer to live (`0.97x`–`1.03x`) with built-in buffer protection (`2s` standard, `3s` with Swap+) — no manual setup needed.
  - *Default* and *Stability* presets remain completely unchanged (`1.0x` fixed speed).

### Fixes & Improvements
- **Auto Catch-up Support for VOD Adblock (Beta)**:
  - When using the *Low latency* preset (or custom live speeds), VOD Adblock now gently catches up and keeps you close to the latest available moment of the recording (~18s safety margin for Twitch's 10-second VOD chunks) without buffering or speed oscillations — and automatically pauses catch-up whenever you manually rewind.
- **Smoother Live Speed Control & Safer Stream Startup**:
  - If your buffer drops too low while using custom live speeds (or the *Low latency* preset), playback gently slows down using your configured minimum speed to rebuild a safe cushion before buffering happens, without oscillating back and forth.
  - Auto catch-up now ignores brief buffer spikes on Swap+ and standard-latency streams, preventing false speed-ups and unexpected buffering.
  - Streams now start with a safer `1.5s` default startup buffer (up from `0.6s`) to avoid starting nearly empty while keeping channel switching fast (custom buffer values are untouched).
  - Playback stays at a steady `1.0x` during classic Swap ad breaks (matching Swap+).
- **Fixed VOD & DVR Chat Freezing After 1–2 Minutes (Mobile & Android TV)**:
  - Fixed an issue where replay chat on standard VODs and Live DVR rewinds would stop updating after 1 to 2 minutes until hiding and reopening the chat.
  - Replay chat now keeps loading smoothly and automatically recovers in the background without clearing existing messages or showing duplicates.
- **Smoother Live Previews on Android TV Home**:
  - Fixed choppy or low-framerate live video previews on the Home screen (especially on lighter Android TV boxes like Mi Box and when preview zoom is enabled), matching the smooth playback of the Following tab while keeping the exact same look.

### Android 6 version

### Install
- **Direct APK**: Download the 1.4.19 APK below and install it over the previous version — your settings and account are kept.
- **Android TV / Fire TV (Downloader app)**: Enter code **`8750269`** (or `aftv.news/8750269`) to always download the latest release automatically.
