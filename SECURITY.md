# Security Policy

## Supported status

Birdfall is an experimental project. Security fixes may be made on the active development branch; no production support or response-time guarantee is offered.

## Reporting a vulnerability

Please do not publish API keys, access tokens, debug App Check tokens, signing credentials, personal data, or exploitable details in a public issue.

Use GitHub's private vulnerability reporting feature for this repository if it is enabled. Otherwise contact the repository owner privately through GitHub.

Include:
- A concise description and impact.
- Steps to reproduce using a test account/device.
- Affected app version, Android version and device model.
- Logs with credentials, tokens, screen contents and personal data removed.

## Credential handling

- Gemini API keys and service-account private keys must never be committed or embedded in the APK.
- GitHub Actions signing secrets must remain in repository Actions Secrets.
- Firebase Android configuration may contain a client API key. Restrict it to the Android package and required APIs; enforce App Check. It is not a substitute for server-side secret storage.
- Never share Firebase App Check debug tokens publicly.
- Rotate any credential that is accidentally exposed.
