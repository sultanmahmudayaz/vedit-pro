# VEDIT PRO v0.1.0

Native Android (Kotlin, Jetpack Compose, Media3 Transformer). Package: `com.veditpro.editor`. UI: English and Bengali (follows phone language). No watermark, no export time limit, no subscription.

## Status: UNTESTED FIRST VERSION
This code was written without an Android SDK, so it has **never been compiled, installed or run**. Expect a few
compile or runtime fixes on the first build. Nothing below is verified on a real device.

## Implemented (in code)
- Import several videos and photos (system photo picker, no storage permission needed)
- Trim (range slider), split at the playhead, duplicate, delete, reorder
- Per-clip filters: B&W, bright, contrast, dark
- Overlay text on the whole video
- Background music from your files (looped to video length)
- Aspect ratios 16:9, 9:16, 1:1, 4:5, 3:4, 21:9 (crop to fill)
- Undo / redo (50 steps)
- Export to MP4 (H.264 + AAC) saved in Movies/VEDIT PRO, with progress, cancel and share

## Not implemented yet (from the original spec)
Multi-track timeline, keyframes, transitions, speed/reverse/freeze, effects beyond 4 filters, color grading,
masks/chroma key, audio tools (voiceover, EQ, waveform), subtitles/SRT, stickers, all AI tools, templates,
resolution/fps/bitrate/HEVC options (export follows the source), autosave/project recovery, proxy previews.
Preview shows the selected clip only; filters and the aspect ratio are applied in the exported file, not live.

## Dependencies (all Apache-2.0)
AndroidX Media3 1.6.1, Jetpack Compose (BOM 2024.10.01), Material3, AndroidX Activity/Lifecycle/Core.
No FFmpeg, no proprietary assets.
