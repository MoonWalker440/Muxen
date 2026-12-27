# Muxen

A video toolbox for Android: mux, sync, convert and subtitle your files on the phone itself.

**Android 9+ · arm64 · Material 3 with AMOLED black · GPL-2.0-or-later**

No computer is needed. Video files are processed on the device. Translation, link downloads and uploads use the internet.

## Muxing
- Add, remove and reorder tracks; edit languages, names, default and forced flags
- Edit metadata, chapters and attachments; extract any track
- Convert containers without re-encoding
- **Presets:** keep your preferred audio and subtitle languages in one tap
- **Batch mux:** match a season's episodes with their subtitles by name
- **Font finder:** attach the fonts that styled `.ass` subtitles need
- **Pre-mux check:** missing fonts, missing languages, duplicate default tracks
- **Rename by template:** `{show} - S{s}E{e} [{res}]`

## Sync and timing
- **Auto sync:** line subtitles up with the speech in the video
- **Audio delay finder:** find the offset between two releases and mux the audio with it
- **Frame rate fix:** convert between 23.976, 24 and 25 fps, plus a manual shift

## Video and audio
- Trim and split at keyframes without re-encoding
- Join parts or episodes
- Screenshot grid and sample clip
- Convert audio to AAC or Opus (stereo)
- Compress to a target size such as 500 MB
- Burn subtitles into the picture
- Erase burned-in (hard) subtitles

## Subtitles
- Extract hard subtitles to `.srt` with on-device OCR (Chinese, Japanese, Korean and more)
- Translate extracted or existing `.srt`, `.vtt` and `.ass` files (free Google service, or AI with your own key)
- Editor with the video frame beside each line; unsure lines are marked
- Find and replace with regular expressions; remove adverts and `[sound]` descriptions
- Two languages in one file
- Name glossary for consistent translation across a season
- Read Blu-ray picture subtitles (PGS) into text

## Links, files and sharing
- Paste or share a link: direct links, Pixeldrain, GoFile, Google Drive, Dropbox
- Inspect, mux or extract from a link; take only the tracks you need
- Download queue with pause, resume, Wi-Fi only and night-only rules
- One tap: link → extract subtitles → translate → mux
- Built-in player for files and links
- Upload to GoFile, Pixeldrain (API key) or Telegram (your bot, files up to 50 MB)
- MediaInfo report to copy, share or save
- CRC32 and SHA-256 verification
- Side-by-side comparison of two releases

## Limits
- DVD (VobSub) picture subtitles are not supported.
- Erase, burn and compress do not support 10-bit, HDR or rotated video. They re-encode the picture, so they take time.
- Trim cuts fall on keyframes, not on the exact second.
- Which audio formats can be converted or matched depends on the phone's decoders (DTS and AC3 often cannot).
- Presets and saved API keys are stored in the app's private storage.

## Build with GitHub Actions
1. Put `SubExtractor.zip` at the top of your repository.
2. Use the included `build.yml` as `.github/workflows/blank.yml`.
3. Run the workflow and download the `Muxen-apk` artifact.

## Privacy
Text for translation goes to the translation service you choose. Uploads go only to the host you pick. The app has no analytics of its own.

## Licence and credits
GPL-2.0-or-later. Built on [MKV Forge](https://github.com/AnantoArafin/mkvforge-android) by AnantoArafin. Uses MKVToolNix, FFmpeg, MediaInfo and ONNX Runtime. See `NOTICE.md` and `LICENSES/`.
