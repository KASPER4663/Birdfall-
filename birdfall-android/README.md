# Birdfall Android application

The current project is **Birdfall**, an experimental Android voice-and-screen assistant using Gemini Live through Firebase AI Logic.

For current project overview, requirements, privacy notes and build instructions, see the repository [README](../../README.md).

## Build locally

- JDK 17
- Android SDK Platform 37
- Android app package: `inc.fun.joyride`
- Firebase Android configuration: `app/google-services.json`

From this directory:

```sh
./gradlew assembleDebug testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Do not commit Gemini API keys, service-account private keys, Firebase App Check debug tokens, signing keystores, signing passwords or local machine configuration. Restrict the Firebase client API key to this Android package and required APIs, and enforce Firebase App Check.

The original Joyride source archive and reference APK are retained at the repository root as historical inputs. The MIT license and upstream copyright notice are preserved in [LICENSE](LICENSE).
