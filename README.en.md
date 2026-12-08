# 笨笨鱼player (Benbenyu Player)

**English** ｜ [简体中文](README.md)

A self-hosted video player for Android, built in the spirit of MX Player: gesture-driven playback, aimed at large local and NAS (SMB) files, plus direct network streams by URL. Playback engine is **libVLC 3.6.2**; UI is Jetpack Compose.

Project page (screenshots, intro): <https://maizioo123.github.io/benbenyu-player/>

Current version: **v0.9.52-beta2** — changes are listed in [CHANGELOG.md](CHANGELOG.md); what comes after 1.0 is in [ROADMAP.md](ROADMAP.md).

Downloads: [Releases](https://github.com/MaizioO123/benbenyu-player/releases/latest) — two ABIs, `arm64-v8a` (phones/tablets) and `x86_64` (emulators, WSA).

## Features

**Browsing**

- Three home tabs: Local videos / Folders / NAS
- Local videos from MediaStore: grid or list, sort by name / date / size / duration either way, thumbnails with duration badge, file size shown
- Choose which local folders to show (subfolders included; nothing selected = everything); changeable later in Settings → Browsing
- Folders via SAF: pick any folder and browse it without media permission; access survives restarts
- NAS over SMB: enter `smb://host/share` plus credentials, browse folders and play directly (folder listing via jcifs-ng, streaming via libVLC)
- Credentials are optional to remember — encrypted with an AES-256-GCM key held in Android Keystore (non-exportable, invalidated by reinstall/device change)
- Network playback by URL: `smb://`, `http(s)://`, HLS (`.m3u8`), `rtsp://`, `ftp://`, `sftp://`, `mms://` — no directory browsing
- Recently played list (up to 20, replay in one tap) and a full history page; recording can be switched off
- NAS cover art: video frames sampled by percentage of duration (avoiding title cards), folder covers from the first video, cached for 90 days; per-directory blocklist for covers
- Hidden entries (dot-files, `Thumbs.db`) are filtered out by default; the NAS tab can toggle them
- List position is remembered per folder — going back from a subfolder or switching tabs keeps your place; reconnecting to the NAS starts at the root top

**Playback**

- libVLC engine: MKV / MP4 / AVI / RMVB / WMV / TS / FLV, DTS / AC3 / EAC3, HEVC 10-bit
- Aspect: fit (default) / crop / stretch / 16:9 / 4:3 / original, recalculated after rotation or split-screen
- Speed 0.25x–4.0x; loop off / single / playlist; A-B repeat; volume boost up to 200%
- Gestures: horizontal drag to seek (≈90 s per screen width), left half for brightness, right half for volume, double-tap left/right ±10 s, double-tap centre play/pause, long-press 2.0x
- The top 84 dp ignores brightness/volume/seek gestures, so pulling down the notification shade never changes them
- Subtitles: embedded track switching, external files, picking a subtitle from the video's NAS folder, automatic same-name matching (up to 3), GBK/Big5 to UTF-8 conversion, ±0.5 s offset, font size / colour / outline
- Audio: multi-track switching, external audio track, language preference (Chinese first), audio delay compensation (−500…+500 ms, applies on Bluetooth by default), S/PDIF passthrough for DTS/AC3 over HDMI
- Resume position with instant seek (no brief playback from zero); per-video memory of speed, aspect, subtitle offset and selected tracks
- Notification and lock-screen controls, background playback, picture-in-picture, audio focus handling, hardware/software decoding switch
- Screenshots to `Pictures/笨笨鱼`, media info panel, folder-as-playlist with auto-advance, playback error hints

**Settings**

- Nine categories: Playback / Picture / Audio / Subtitles / Covers & cache / Decoder & network / Browsing / Gestures / Diagnostics
- Diagnostic log viewer and exporter, with credentials automatically redacted

## Download

Get the latest APK from [Releases](https://github.com/MaizioO123/benbenyu-player/releases/latest):

- `benbenyu-v<version>-arm64.apk` — phones and tablets (arm64-v8a)
- `benbenyu-v<version>-x86_64.apk` — emulators, WSA, x86 devices

Both are signed with the same key as previous versions, so installing over an older build keeps your settings.

## Known limitations

- SMB1 is not supported (libsmb2 does not implement it)
- Folder listing (jcifs-ng) and playback streaming (libVLC's own SMB module) are two separate implementations, so credentials are passed to each of them
- Dolby Vision profile 5 cannot be decoded correctly: neither libVLC nor MX Player requests the `video/dolby-vision` hardware path, so colours come out wrong. Evaluated and intentionally not supported
- Larger APK than ExoPlayer-based players, and a slightly slower first start (libVLC native libraries)
