# Birdfall architecture and Stage 1 migration boundaries

## Stage 1 baseline

The source archive `Birdfall-branded-source.zip` contains the complete Joyride 0.1.25 Android Gradle project under the top-level directory `joyride-0.1.25/`. The extracted project is a conventional single-module Android application:

- `app/`: Android application module, manifest, Kotlin/Java app code, resources, instrumentation tests and unit tests.
- `kernel/service/src/`: native Android session service, accessibility, window/overlay, pointer, gesture, editor, ink, video and voice UI components. Gradle adds this directory to the app source sets.
- `kernel/runtime/skydive/`: JavaScript session protocol and command/runtime adapters, packaged as Android assets.
- `tests/`: Node.js protocol regression tests.
- `gradle/`, Gradle Kotlin DSL files and wrapper: Android build configuration.
- `branding/`, `docs/`, `fastlane/`: brand assets, project documentation and store metadata.

The repository's source archive and `joyride.apk` are retained as original inputs. The APK is a reference artifact only; it is not unpacked, patched or replaced by Stage 1.

## Target Birdfall boundary

Birdfall will keep device capabilities behind a native Android boundary and make the AI provider a replaceable adapter. The intended dependency direction is:

```text
Android UI / session lifecycle
          |
          v
Birdfall session coordinator
          |
          +---- AI provider interface ---- Gemini adapter / future provider adapters
          |
          +---- Device capability interface
                    |
                    +---- Accessibility actions
                    +---- Screen capture / MediaProjection
                    +---- Microphone capture
                    +---- Gestures, pointer and text editing
                    +---- Windows, overlays and foreground service
          |
          +---- Media transport interface
                    |
                    +---- Existing WebRTC/media pieces (retain until compatibility is proven)
```

The provider adapter owns provider-specific authentication, connection setup, message/event translation, tool/function-call mapping, error normalization and reconnection policy. Native device services must not depend on Gemini SDK types or provider-specific wire messages. The coordinator passes typed requests/events across the boundary.

## Existing components to preserve

The following are existing source areas, not claims that every component is already provider-independent:

- Android entry point and setup/UI: `app/src/main/java/inc/fun/joyride/MainActivity.kt`, `AccessGuide.kt`, `ControlsWait.kt`, widget and Quick Settings tile code.
- Accessibility and device control: `kernel/service/src/inc/fun/joyride/skydive/SkydiveWindows.kt`, `SkydiveGesture.kt`, `SkydivePointer.kt`, `SkydiveEditor.kt`, `SkydiveInk.kt`, `InkMarks.kt`, `CursorIdle.kt`.
- Screen/media/session lifecycle: `SkydiveForeground.kt`, `SkydiveVideo.kt`, `SkydivePeer.kt`, `SkydiveSignaling.java`.
- Voice presentation: `VoiceBars.kt`, `VoiceSpectrum.java`.
- UI/artwork and Android resources under `app/src/main`.

Keep these working while the AI connection is replaced. Refactor only after call sites and tests establish the current contracts.

## Migration boundaries

### Provider-specific code to isolate and replace later

- `app/src/main/java/inc/fun/joyride/ChatLogin.kt`
- `app/src/main/java/inc/fun/joyride/ChatCredentials.kt`
- `app/src/main/java/inc/fun/joyride/SignInService.kt`
- `kernel/runtime/skydive/session.mjs`
- `kernel/runtime/skydive/commands.mjs`
- `kernel/runtime/skydive/android.mjs`
- `kernel/runtime/skydive/peer.mjs`
- `kernel/service/src/inc/fun/joyride/skydive/SkydiveSignaling.java`
- Provider-dependent portions of `SkydivePeer.kt`, `SkydiveForeground.kt` and `MainActivity.kt`.

These files are not deleted or rewritten in Stage 1. Their current protocol, auth, lifecycle and device responsibilities must be mapped before later changes.

### Security and privacy constraints for the future Gemini adapter

- Never embed a long-lived Gemini API key in the APK, source tree, logs or client-side assets.
- Treat Gemini API credentials and a Gemini consumer subscription as separate products; a subscription does not itself establish API entitlement or billing.
- Use a backend/token-broker design or another supported short-lived credential mechanism before shipping.
- Keep screen and microphone capture explicit, visibly indicated, permission-gated and stoppable by the user.
- Validate every model-requested device action against an allowlist and the current Android permission/accessibility state. Add confirmation for consequential actions.
- Do not transmit screen/audio data until the user has started a session and the required permissions are granted.

## Stage 1 rules

1. Work only on `birdfall-dev` and `birdfall-gemini`; never commit Stage 1 work to `main`.
2. Do not alter or replace `joyride.apk`.
3. Do not delete existing functionality or remove existing provider files until a tested replacement exists.
4. Keep the original archive intact as the recoverable source baseline.
5. Record each migration step and test outcome in this document or a linked change log.

## Current verified baseline facts

- Archive root: `joyride-0.1.25/`.
- Android project root within archive: `joyride-0.1.25/` (contains `settings.gradle.kts`, root `build.gradle.kts`, `gradlew` and `app/`).
- Gradle project name is currently `Joyride`; Android namespace/application ID are currently `inc.fun.joyride`.
- The Android manifest declares microphone, network, foreground-service and MediaProjection permissions and registers an AccessibilityService.
- The app module includes `kernel/service/src` as source and `kernel/runtime` as assets.
- No Android build or device instrumentation run is claimed by this Stage 1 documentation commit.
