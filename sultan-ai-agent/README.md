# Sultan AI Agent

A personal AI agent for a non-rooted Android phone (Android 10+). It answers in Bangla, English or Banglish, plans tasks, operates apps with your approval and reports what it did.

- **AI:** Claude, OpenAI, Gemini, or an offline GGUF model through llama.cpp, behind one interface
- **Control:** sending, posting, deleting and settings changes always ask first; a Stop bar is visible while it works
- **Phone:** Accessibility Service, app intents, reminders, workflows, optional Shizuku and Tasker

| Document | |
|---|---|
| [Download the APK](release/SultanAIAgent-1.0.0-release.apk) | Signed release, 16 MB |
| [Install](docs/INSTALL.md) | Installing the APK on a Xiaomi/Redmi phone |
| [Set-up](docs/SETUP.md) | First use, permissions, connected apps, voice, workflows |
| [AI configuration](docs/API.md) | Claude, OpenAI, Gemini, proxy, offline models |
| [Build](docs/BUILD.md) | Building, signing, testing |
| [Release notes](docs/RELEASE_NOTES.md) | |
| [Test report](docs/TEST_REPORT.md) | What was tested, what was not, known limitations |

`core/` is the platform-independent agent engine, `llama/` the llama.cpp binding, `app/` the Android app, `backend/` the optional API-key proxy.
