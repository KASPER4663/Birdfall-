# Birdfall Gemini credential broker

Status: architecture decision accepted; implementation is staged behind explicit deployment configuration.

## Decision

Use a private server-side credential broker. The Gemini API credential remains in the server's secret manager and is never shipped in the APK, Android resources, JavaScript assets, Gradle configuration, Git history or logs.

For Gemini Live, the preferred low-latency pattern is:
1. Android authenticates to Birdfall's backend using a Birdfall session identity.
2. Backend validates the caller, rate limits the request, and creates a short-lived, narrowly scoped Gemini Live credential using the official Google Gen AI SDK/API.
3. Backend returns only that short-lived credential and the session configuration needed by the client.
4. Android establishes the Gemini Live connection using the official Gemini protocol.
5. Android sends audio/video and receives model events; native actions remain behind Birdfall's allowlisted device-command interface.
6. Backend records minimal security/usage metadata, never raw screen/audio content by default.

The broker must not be an unauthenticated endpoint that mints tokens for anyone. Require authenticated users or a device enrollment mechanism, request quotas, per-user rate limits, Play Integrity/App Check where applicable, and abuse monitoring.

## Proposed API contract

POST /v1/live-sessions accepts requested capabilities (audio, screen, function calling). The server chooses the model and permitted tools. It returns provider=gemini, the server-selected model, a short-lived Live credential, expiry timestamp and session configuration. This response contract is illustrative and must be aligned with the selected official Gemini Live API version before implementation.

DELETE /v1/live-sessions/{sessionId} terminates broker-tracked session state where supported.

## Credential lifecycle

- Store the long-lived Gemini API key only in a cloud secret manager (for example, Google Secret Manager).
- Inject it into the backend at runtime; do not store it in the repository.
- Use the shortest supported credential lifetime and narrowest supported session constraints.
- Do not log API keys, ephemeral credentials, authorization headers, prompts, audio, screenshots or transcripts.
- Rotate the server key if exposure is suspected.
- Return generic client errors; keep provider error details in redacted server diagnostics.

## Native app boundary

Android should depend on a Birdfall LiveSessionProvider abstraction, not OpenAI or Gemini SDK classes. The provider adapter owns connection establishment, protocol translation, reconnect policy and normalized events. Native device services expose only explicit typed actions to the coordinator.

Preserve the existing MediaProjection, microphone, accessibility, gesture, overlay, text editing and voice UI components. Do not route arbitrary model-generated strings to shell commands or unrestricted accessibility actions.

## Deployment choice

Target: Google Cloud Run (HTTPS service), with Gemini API key stored in Secret Manager. Use a separate development project/service from production. Do not deploy until the user creates/selects the Google Cloud project, enables API access and configures the secret. No secret values belong in GitHub.

## Implementation gates

1. Extract the full Android source tree into a proper project directory on birdfall-gemini.
2. Add the broker service and automated tests for auth, rate limits, token expiry, invalid input and redacted errors.
3. Verify the exact Gemini Live API model, version, credential minting method, and client transport from current official docs.
4. Implement Android provider interfaces and Gemini adapter without changing native capture/control services.
5. Replace old OpenAI auth and Skydive signaling only after the Gemini session path passes tests.
6. Run unit tests, Android build and device-level microphone/screen/accessibility tests.

## Non-goals

- Do not use Gemini Plus consumer subscription as API authentication.
- Do not commit API keys, Firebase service-account JSON, debug App Check tokens or Cloud Run secrets.
- Do not change main or modify joyride.apk.
- Do not delete legacy OpenAI code until the Gemini replacement is tested and a rollback path exists.
