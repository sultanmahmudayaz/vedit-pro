# How to get the VEDIT PRO APK (no programming needed)

You do not need a computer program installed. GitHub (free) builds the APK for you.

1. Create a free account at github.com.
2. Click **+** (top right) → **New repository**. Name it `vedit-pro`. Choose **Private**. Click **Create repository**.
3. On the new repository page click **uploading an existing file**.
4. Unzip `VEDIT_PRO.zip` on your phone or computer. Drag **everything inside the VEDIT_PRO folder**
   (including the hidden `.github` folder) into the upload page. Click **Commit changes**.
   Tip: the `.github/workflows/build-apk.yml` file must end up in the repository, or nothing will build.
   If your phone cannot upload hidden folders, use a computer for this step.
5. Click the **Actions** tab. Open **Build APK**. Wait about 5–10 minutes for a green tick.
   If it is red, open it, copy the error text and send it to me. I will fix the code.
6. Open the finished run, scroll to **Artifacts**, download **VEDIT_PRO-apk**, unzip it,
   and copy `app-release.apk` to your phone.
7. Tap the APK on your phone. Allow "Install unknown apps" when asked.

## Building with Android Studio instead
Open this folder in Android Studio (Ladybug or newer), let it sync, then **Build → Build APK(s)**.
Or from a terminal with Gradle 8.9+ and JDK 17: `gradle assembleRelease`.
Output: `app/build/outputs/apk/release/app-release.apk` (signed with the debug key, fine for personal use).
