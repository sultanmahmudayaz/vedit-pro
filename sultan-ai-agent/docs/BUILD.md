# Building

Needs JDK 21, Android SDK platform 36, build-tools 36.0.0, NDK 28.2.13676358 and CMake 3.31.6. llama.cpp is downloaded at a pinned commit during the first build.

```bash
export ANDROID_HOME=/path/to/sdk
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug   # tests that need no device
./gradlew :app:assembleDebug :app:assembleRelease            # APKs in app/build/outputs/apk
./gradlew :app:connectedDebugAndroidTest                     # needs an emulator or phone; replaces the installed debug app
cd backend && pip install -r requirements.txt pytest && pytest
```

`./gradlew -DcoreOnly :core:test` runs the engine tests without an Android SDK. `-PllamaCppDir=/path` uses a local llama.cpp checkout.

## Signing

Create `keystore.properties` in this folder. Git ignores it and `*.jks`:

```properties
storeFile=/safe/place/sultan-release.jks
storePassword=...
keyAlias=sultan
keyPassword=...
```

To create a new key instead: `keytool -genkeypair -keystore sultan-release.jks -alias sultan -keyalg RSA -keysize 4096 -validity 10950`.

**Keep the key and its password.** Without them an update cannot be installed over the existing app. Never commit or share them. Without `keystore.properties` the release APK is built unsigned, which is what CI does.

## CI

`.github/workflows/sultan-ai-agent.yml` builds and tests every push and runs the device tests on Android 11, 14 and 15 emulators. Results, screenshots and logs are attached to the run. The signed release APK of each version is in `release/`.
