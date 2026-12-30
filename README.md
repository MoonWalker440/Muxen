# 🎬 Muxen

<p align="center">
  <strong>Your all-in-one video toolbox, right in your pocket.</strong><br>
  Mux, sync, convert, extract, translate and manage your media — directly on Android.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android-green?logo=android" alt="Android">
  <img src="https://img.shields.io/badge/Android-9%2B-brightgreen" alt="Android 9+">
  <img src="https://img.shields.io/badge/Architecture-arm64-blue" alt="arm64">
  <img src="https://img.shields.io/badge/Design-Material%203%20%7C%20AMOLED%20Black-8A2BE2" alt="Material 3 AMOLED">
  <img src="https://img.shields.io/badge/License-GPL--2.0--or--later-orange" alt="GPL-2.0-or-later">
</p>

> **Muxen is a modification of [MKV Forge](https://github.com/AnantoArafin/mkvforge-android).**
> It builds on the original project with its own features, workflow and refinements. Huge credit to [AnantoArafin](https://github.com/AnantoArafin) for the original work.

No computer required. Your media is processed right on your device. Internet access is used for translation, link downloads and uploads.

---

## ✨ Features

### 🧩 Muxing & track management
- Add, remove and reorder tracks; edit languages, names, default and forced flags.
- Manage metadata, chapters and attachments, or extract any track.
- Convert containers without re-encoding.
- **🎛️ Presets:** keep your preferred audio and subtitle languages one tap away.
- **📦 Batch mux:** match a season's episodes with subtitles by filename.
- **🔤 Font finder:** attach fonts required by styled `.ass` subtitles.
- **🩺 Pre-mux check:** detect missing fonts, missing languages and duplicate default tracks.
- **✍️ Rename by template:** `{show} - S{s}E{e} [{res}]`

### ⏱️ Sync & timing
- **🤖 Auto sync:** align subtitles with speech in the video.
- **🎧 Audio delay finder:** calculate the offset between two releases and mux the audio with it.
- **🎞️ Frame-rate fix:** convert between 23.976, 24 and 25 fps, with an option for manual shifting.

### 🎥 Video & audio tools
- ✂️ Trim and split at keyframes without re-encoding.
- 🔗 Join video parts or episodes.
- 🖼️ Generate screenshot grids and sample clips.
- 🔊 Convert audio to AAC or Opus (stereo).
- 📉 Compress video to a target size, such as 500 MB.
- 🔥 Burn subtitles into the video.
- 🧽 Erase burned-in (hard) subtitles.

### 💬 Subtitle studio
- 🧠 Extract hard subtitles to `.srt` using on-device OCR (Chinese, Japanese, Korean and more).
- 🌐 Translate extracted or existing `.srt`, `.vtt` and `.ass` files using a free Google service or AI with your own API key.
- 📝 Edit subtitles with the video frame beside each line; uncertain lines are marked.
- 🔎 Find and replace with regular expressions; remove adverts and `[sound]` descriptions.
- 🌍 Combine two languages in one subtitle file.
- 📖 Use a name glossary for consistent translations across a season.
- 💿 Read Blu-ray picture subtitles (PGS) into text.

### 🔗 Links, downloads & sharing
- 📥 Paste or share links from direct URLs, Pixeldrain, GoFile, Google Drive and Dropbox.
- 🧰 Inspect, mux or extract from a link — keep only the tracks you need.
- ⏳ Download queue with pause, resume, Wi-Fi-only and night-only rules.
- ⚡ **One-tap workflow:** link → extract subtitles → translate → mux.
- ▶️ Built-in player for local files and links.
- ☁️ Upload to GoFile, Pixeldrain (API key required) or Telegram (your bot; files up to 50 MB).
- 📊 Generate MediaInfo reports to copy, share or save.
- 🔐 Verify files with CRC32 and SHA-256.
- ⚖️ Compare two releases side by side.

### 🧰 Everyday tools
- **Task center:** every running and finished job in one place, with retry.
- **Error report:** copy the failure details and log in one tap.
- **Short test run:** try burn or compress on 30 seconds first.
- **Save folder:** choose where tool and download results go.
- Search tools, and pin favourites to the home screen.
- Back up and restore presets, glossary and choices. API keys are not included.

---

### 🎚️ Studio tools
- Track table for many files at once, and copying one file's track setup to a whole season
- MP4 / MOV output with fast start, unencrypted Blu-ray playlist (MPLS) import
- Delay and stretch with live preview, chapters from scene changes, AniList / TMDB titles and cover art
- Custom mkvmerge options with command preview, save and reload jobs
- Subtitle studio: waveform timeline, split, merge, reorder, reading-speed warnings, spell check, two-point sync, snap to scene changes
- ASS style editor with preview, position, fade and karaoke
- H.264 / HEVC / AV1 encoding with quality mode, crop, black-bar removal, deinterlace, denoise and logo
- AAC / FLAC / Opus, 5.1 downmix control and loudness normalisation
- Damage scan and repair, bitrate graph, frame comparison slider, SSIM / PSNR score

## ⚠️ Current limitations

- 10-bit and HDR video is converted to 8-bit SDR when encoding
- 5.1 output is AAC or FLAC, not Opus; AV1 needs Android 14 and a supporting encoder
- Quality score is SSIM and PSNR, not VMAF
- DVD (VobSub) picture subtitles are not supported.
- Erase, burn and compress do not support 10-bit, HDR or rotated video. These operations re-encode the picture and may take time.
- Trim cuts are made at keyframes, not necessarily at the exact second selected.
- Audio conversion and matching depend on your phone's decoders; DTS and AC3 may not be supported.
- Presets and saved API keys are stored in the app's private storage.

## 🔒 Privacy
- Text submitted for translation is sent to the translation service you choose.
- Uploads are sent only to the hosting service you select.
- Muxen has no built-in analytics of its own.

## 🙌 Credits & licence
Muxen is licensed under **GPL-2.0-or-later**.

- Original project: [MKV Forge](https://github.com/AnantoArafin/mkvforge-android) by [AnantoArafin](https://github.com/AnantoArafin).
- Built with: MKVToolNix, FFmpeg, MediaInfo and ONNX Runtime.

See [`NOTICE.md`](NOTICE.md) and [`LICENSES/`](LICENSES/) for notices and third-party licence information.

---

<p align="center">
  <i>Made for people who love having control over their media. 🎞️</i>
</p>
