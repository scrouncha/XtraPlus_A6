# XtraPlus 1.4.9.8 Android 6

### Performance & Memory Optimization
- **Smoother Android TV Home Scrolling**:
  - Replaced real-time GPU blur passes on ongoing/missing VOD thumbnails on TV Home with a pre-blurred, Coil-cached placeholder so scrolling rows with recent VODs stays smooth even on entry-level Android TV boxes.
  - Added bounded Coil image decode sizes across TV Home avatars, stream/VOD/clip thumbnails, and category covers to reduce Bitmap RAM usage on 1.5–2 GB TV devices while keeping crisp 1080p/4K visuals.
- **Smoother Swap+ & Live Sync Transitions**:
  - Tuned the *Sync to live* buffer margin (4s with Swap+, 2.5s on standard HLS) and kept Swap+ shadow refreshes active through the end-of-ad handoff so catching up to live keeps extra headroom for seamless transitions.
- **Cleaner Background VOD History Sync**:
  - Unified mobile and settings VOD history sync calls onto the shared supervised IO coroutine scope, eliminating ad-hoc background scopes on resume and toggle changes.

### Maintenance & Codebase Quality
- **Dead Code & Compiler Warning Cleanup**:
  - Removed obsolete legacy helpers and eliminated over 85% of Kotlin compiler warnings across the codebase with zero functional changes.
- **Modular Codebase Structure**:
  - Split the three largest UI modules (`MobileBottomSheets`, `TvWallpaper`, and `TvHomeScreen`) into smaller, focused files while preserving 100% of existing behavior and public APIs.

### Android 6 version

### Install
Download the 1.4.9.8 APK below and install it over the previous version — your settings and account are kept.
