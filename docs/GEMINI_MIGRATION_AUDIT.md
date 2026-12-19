# Birdfall provider dependency audit — Gemini migration

Audit source: `Birdfall-branded-source.zip` (Joyride 0.1.25 source tree). This is an inventory and migration plan, not a claim that the Gemini integration is complete.

## Executive result

The current app is not merely using ChatGPT for sign-in. Its live-control session depends on OpenAI's ChatGPT OAuth credentials and the proprietary Skydive signaling/session protocol. A Gemini migration must replace both authentication and the live-session transport/protocol. Android device-control services are reusable and should remain behind a provider-neutral interface.

## Direct OpenAI / ChatGPT dependencies

| Area | Source | Current coupling | Required migration |
|---|---|---|---|
| Browser OAuth | `app/src/main/java/inc/fun/joyride/ChatLogin.kt` | OpenAI issuer `auth.openai.com`, client ID, OAuth scopes, PKCE callback, token exchange and refresh | Replace with Gemini credential provisioning; no Google consumer-account OAuth assumption |
| Token/account parsing | `app/src/main/java/inc/fun/joyride/ChatCredentials.kt` | Reads OpenAI JWT claim `https://api.openai.com/auth` and `chatgpt_account_id` | Replace with provider-neutral credential/session representation; remove workspace routing |
| Sign-in foreground service | `app/src/main/java/inc/fun/joyride/SignInService.kt` | Keeps browser OAuth loopback listener alive | Rework only if the selected credential flow needs it; may be unnecessary for API-key provisioning |
| UI and app state | `app/src/main/java/inc/fun/joyride/MainActivity.kt` | ChatGPT sign-in labels, OpenAI errors, ChatLogin types, account switching, sign-out and sign-in lifecycle | Replace with Gemini connection/credential state and Gemini-specific safe errors |
| Realtime signaling | `kernel/service/src/inc/fun/joyride/skydive/SkydiveSignaling.java` | Calls `https://chatgpt.com/realtime/sd`, adds Bearer token and `ChatGPT-Account-Id`, sends Skydive SDP/session payload | Replace with Gemini Live API session transport and setup/event protocol |
| Peer/session startup | `kernel/service/src/inc/fun/joyride/skydive/SkydivePeer.kt` | Obtains ChatLogin credentials and starts the Skydive WebRTC peer/signaling flow | Split generic capture/media lifecycle from Gemini transport; implement the selected Gemini Live transport |
| Foreground session | `kernel/service/src/inc/fun/joyride/skydive/SkydiveForeground.kt` | Uses Skydive-specific timing, peer, RPC operations and denial behavior | Keep native service lifecycle and device actions; replace provider-specific command/event dispatch |
| JS session protocol | `kernel/runtime/skydive/session.mjs` | Skydive event/session schema, tool calls and lifecycle | Replace with Gemini Live event adapter; preserve device action handlers behind a normalized command interface |
| JS commands and Android bridge | `kernel/runtime/skydive/commands.mjs`, `android.mjs` | Skydive command names and JS-to-native RPC mapping | Audit command semantics and map Gemini function calls to a strict allowlisted native command schema |
| Tests | `ChatLoginTest.kt`, `ChatCredentialsTest.kt`, `tests/skydive.test.mjs`, related protocol tests | Assert OpenAI OAuth, JWT workspace claims and Skydive message protocol | Replace auth/protocol tests with Gemini credential, setup, event, tool-call, reconnect and failure tests |

## Other ChatGPT/OpenAI references

- `MainActivity.kt`: user-facing strings “I'm powered by ChatGPT”, “Sign in with ChatGPT”, OpenAI connection/sign-in errors and a ChatGPT-named coroutine.
- `README.md`: describes OpenAI Skydive eligibility, ChatGPT sign-in, screen/microphone sharing with OpenAI and non-affiliation.
- `CHANGELOG.md`: mentions ChatGPT account/workspace switching.
- `ChatCredentials.kt`: OpenAI JWT namespace and account claim.
- `SkydiveSignaling.java`: ChatGPT account header, endpoint and Skydive entitlement parsing.
- `app/src/androidTest/.../ChatLoginTest.kt`, `app/src/test/.../ChatCredentialsTest.kt`: tests bound to the old auth model.
- Store metadata and older changelog files may contain Joyride/OpenAI/Skydive naming; these are documentation/branding, not runtime API dependencies.
- The package ID `inc.fun.joyride`, Kotlin package paths, and internal class names containing `Skydive` are legacy identifiers. They are not all direct ChatGPT dependencies and should not be mass-renamed during the API migration.

## Capabilities to preserve

The following are native/device functionality, not OpenAI authentication, and should not be removed:

- `SkydiveWindows.kt`: Android AccessibilityService and screen/window observation.
- `SkydiveVideo.kt`: screen capture frame handling/encoding.
- `SkydiveForeground.kt`: foreground session lifecycle and Android permission/session handling (provider-specific portions to be separated).
- `SkydiveGesture.kt`, `SkydivePointer.kt`, `SkydiveEditor.kt`: gestures, pointer and text-edit actions.
- `SkydiveOverlays.kt`, `SkydiveAnnouncement.kt`, `SkydiveInk.kt`, `SkydiveBubble.kt`, `InkMarks.kt`: overlays, announcements and annotations.
- `VoiceBars.kt`, `VoiceSpectrum.java`: voice UI.
- `MainActivity.kt`, widgets, Quick Settings tile, setup/accessibility UI and Android resources.

## Gemini migration design

1. Define provider-neutral interfaces for credentials, realtime session transport, normalized model events and device tool calls.
2. Implement a Gemini Live adapter. It must send Gemini's own session setup and parse Gemini's own server events; do not send the old Skydive JSON envelope.
3. Convert existing microphone audio and screen frames to the formats required by the selected Gemini Live API/model.
4. Map Gemini function calls to a fixed allowlist of native actions. Validate arguments and permission state; require confirmation for consequential actions.
5. Preserve Android capture, accessibility, overlays, gesture and media components where their current contracts remain valid.
6. Replace OpenAI-specific tests and documentation after the new behavior is in place.

## Credential safety decision

Do not embed the user's long-lived AI Studio API key in source code, Gradle files, assets or a distributable APK. Google recommends a protected backend or Firebase AI Logic with App Check for mobile client access. A development-only user-entered key can be used for a local prototype only if explicitly treated as extractable and never shipped as a production credential.

Before implementing credential storage, choose one supported path:
- Firebase AI Logic with App Check and the supported Live API integration; or
- a small backend/token broker that keeps the Gemini API key server-side and issues short-lived session credentials.

A Gemini consumer subscription (Gemini Plus) is not itself an API key or API billing entitlement.

## Audit boundaries and status

- Audited source archive contents and identified direct OpenAI auth/session references.
- No original APK was changed.
- No functional Android capability was deleted.
- No Gemini authentication or live session is claimed as implemented by this audit.
- A full Android build/device test is still required after implementation.
