# Birdfall

Birdfall is an experimental Android voice-and-screen assistant. It connects to Gemini Live through Firebase AI Logic and uses Android's supported accessibility and screen-capture APIs to help carry out user-requested actions on the device.

> **Status:** Experimental development build. Not production-ready. Gemini Live integration and Android device behavior are still being tested.

## What it does

- Voice conversations using Gemini Live.
- Screen sharing through Android MediaProjection, started with explicit user consent.
- Screen understanding using accessibility information and on-device text recognition.
- User-requested taps, swipes, scrolling and text entry through Android accessibility/gesture APIs.
- A visible foreground session that the user can stop.

Birdfall cannot inspect hidden/background app screens. Android permissions, secure UI, app restrictions and individual apps may limit available actions. Do not rely on it for financial, medical, safety-critical or other consequential tasks.

## Requirements

- Android 13 or later (API 33+).
- ARM64 Android device.
- Microphone and screen-capture permissions when starting a session.
- Accessibility service enabled by the user for device-control features.
- A Firebase project configured for Firebase AI Logic and Gemini Live.

## Build

1. Install JDK 17 and Android SDK Platform 37 / Build Tools supported by the project.
2. Place your Firebase Android configuration at `birdfall-android/app/google-services.json`. Register the Android app with package ID `inc.fun.joyride`.
3. From `birdfall-android/`, run:

   ```sh
   ./gradlew assembleDebug testDebugUnitTest
   ```

4. The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

The Firebase configuration file contains a Firebase client API key, not a Gemini server secret. Restrict that key to the Android package and required Google APIs in Google Cloud Console, and enforce Firebase App Check. Never place a Gemini API key, service-account private key, signing keystore or signing password in the repository or APK.

## Privacy and security

- Screen and microphone data are transmitted to Gemini only during a user-started session.
- The user must grant Android permissions and can stop the session.
- Device actions are mediated by the Android app; model output is not an unrestricted shell.
- Never commit API keys, service-account credentials, App Check debug tokens, keystores, passwords, `.env` files or local machine configuration.
- Report security issues privately; see [SECURITY.md](SECURITY.md).

## Project structure

- `birdfall-android/`: Android application source and Gradle project.
- `backend/`: credential-broker architecture notes and an isolated text-only compatibility prototype; not part of the Android runtime.
- `docs/`: architecture, migration and release notes.
- `Birdfall-branded-source.zip`: retained original source archive.
- `joyride.apk`: retained original reference APK; not the current Birdfall build.

## License and attribution

The Android source includes upstream Joyride-derived work licensed under the MIT License. Preserve the upstream copyright and license notice when redistributing those portions. Birdfall's modifications and branding do not imply affiliation with Google, Firebase, Gemini, OpenAI or the upstream Joyride authors.

See [birdfall-android/LICENSE](birdfall-android/LICENSE).
