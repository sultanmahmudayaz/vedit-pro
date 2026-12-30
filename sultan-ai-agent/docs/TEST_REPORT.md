# Test report — version 1.0.0 (30 December 2026)

**No physical phone was used.** Device tests ran on Android emulators without hardware acceleration. Nothing here was tested on a Xiaomi/Redmi phone, MIUI or HyperOS.

## Results

| Test | Where | Result |
|---|---|---|
| Agent engine, providers, safety rules, offline commands: 39 tests | JVM | Passed |
| All screens in Bangla/English and light/dark, database, backup: 5 tests | Robolectric | Passed |
| Proxy backend: 15 tests, simulated providers | Python | Passed |
| Device tests: 14 tests, debug build | Emulator, Android 11 (x86_64) | Passed |
| Device tests: 14 tests, debug build | Emulator, Android 14 (x86_64) | Passed |
| Signed release: install, start, quick command, reminder notification, encrypted key, offline engine, Stop | Emulator, Android 11 | Passed by hand |
| Signed release: install, Bangla interface, open another app, history, permissions | Emulator, Android 14 | Passed by hand |
| Invalid key is recognised and explained | Live Claude, OpenAI and Gemini servers | Passed for all three |
| arm64 libraries from the release APK: three CPU types, real Gemma 4 E2B and Qwen 3.5 0.8B | ARM emulation (QEMU) with Android's own loader | Passed |
| Offline model quality: 8 prompts, one run per model | PC | See below |
| APK signature, 16 KB alignment, Android lint | Build tools | Valid; lint has no errors |

The device tests operate a real second app through the Accessibility service: open it, read it, type Bangla text, ask on the overlay before Send, send only after **Allow**, decline, **Stop**, refuse a password field, hide a login code, respect per-app rules, switch providers, and show a reminder. The AI replies in them came from a scripted server.

### Offline models

| Model | Observed |
|---|---|
| Gemma 4 E2B Q4_0 | Opened the app in English and Bangla, set a Banglish reminder, summarised a screen, correct Bangla fact. Sometimes answered an English question in Banglish |
| Qwen 3.5 0.8B Q8_0 | English commands and screen summary worked; failed the Banglish reminder and a Bangla fact |
| Qwen 2.5 1.5B, Qwen 3.5 4B | Unreliable in this app; not offered |

## Found and fixed during testing

- Crash when a task ended before its notification appeared
- Login codes worded as "your code is 123456" were not removed before the text went to the AI
- Reading a field right after typing could return the old text
- A screen still opening was treated as forbidden
- Local models received the wrong chat format, which made their tool use unreliable
- A saved key still showed "not set up" until the page was reopened

## Not tested

- A successful answer from the real Claude, OpenAI or Gemini service (needs your key)
- Speech recognition and spoken replies (no microphone or speech service in the emulator)
- WhatsApp, Gmail, Facebook, Messenger, Telegram and the other listed apps themselves; their links were only checked as data
- Shizuku, Tasker, app lock/fingerprint, floating button, photo attachment
- Model download inside the app (the files and checksums were verified on a PC), restart of the phone, scheduled workflows over hours
- Speed, memory use, heat and battery on a real phone
- The GitHub Actions workflow: GitHub had not assigned it a machine

## Known limitations

- Screen control depends on what each app exposes. An app update can change it, and some screens (banking, protected video, some games) cannot be read.
- MIUI/HyperOS may stop background work unless Autostart, pop-up windows in the background and unrestricted battery are allowed.
- Android 13+ requires "Allow restricted settings" before Accessibility can be turned on for an app installed from a file.
- Offline models are weak at multi-step tasks and cannot see pictures. A 2.8 GB model may be stopped by Android if other apps use the memory.
- Gmail, Drive and Photos are used through their screens, not through Google sign-in.
- Facebook removes prefilled text, and WhatsApp opens a chat only by phone number.
- Speech recognition normally uses Google's service and may process audio online. Banglish recognition varies.
- An OpenAI or Gemini default model name may be out of date; choose from your account's list.

## Compatibility

Android 10 or later, 64-bit. Target Android 15. Devices with 8 GB RAM can try the 2.8 GB model; with less, use the 0.8 GB one.

## Security notes

- The agent asks before sending, posting, deleting and changing settings. The decision is made by the app, not by the AI.
- With a cloud AI, your messages, saved memories and the screen text a task needs go to that provider.
- Removing secrets from text is based on patterns and can miss unusual wording. Do not open private codes on screen during a task.
- Text in apps and web pages can try to mislead the AI. Read each approval before pressing **Allow**.
- An API key on a phone is less safe than one on your own server; see [API.md](API.md).
