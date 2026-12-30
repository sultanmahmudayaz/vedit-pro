# Installing

Needs Android 10 or later and a 64-bit processor. The app takes about 45 MB; an offline model needs 1–3 GB more.

1. Download `SultanAIAgent-1.0.0-release.apk` on the phone and tap it in **Downloads** or the File Manager.
2. If Android says the browser or file manager may not install apps, tap **Settings**, turn on **Allow from this source**, go back and tap **Install**.
3. MIUI/HyperOS may show a waiting screen or a security scan, and Google Play Protect may say it does not know the developer. That is expected for an app that does not come from a store. Continue only if you downloaded the file from your own link.
4. Open **Sultan AI Agent**, choose the language and tap **Start**.

## Accessibility on Android 13 and later

Android blocks Accessibility for apps installed from a file until you allow it:

1. Try to turn it on once: **More → Permission Center → Accessibility → Turn on**. Android shows "Restricted setting".
2. Open the phone's **Settings → Apps → Manage apps → Sultan AI Agent**, tap **⋮** (top right) → **Allow restricted settings**.
3. Turn Accessibility on again under **Settings → Additional settings → Accessibility → Downloaded apps → Sultan AI Agent**.

Menu names differ slightly between MIUI and HyperOS versions.

## Xiaomi / Redmi background settings

**More → Permission Center → Xiaomi / Redmi settings** opens these pages:

- **Autostart:** on
- **Other permissions → Display pop-up windows while running in the background:** allowed (the agent needs this to open another app during a task)
- **Battery saver:** No restrictions

## Updating and removing

An update installs over the old version only if it is signed with the same key. The debug APK has the same package name but a different key, so remove one before installing the other. Removing the app deletes its memory, history and models; export the memory first (**Memory → Export**).
