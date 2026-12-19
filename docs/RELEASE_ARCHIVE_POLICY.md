# Birdfall release archive policy

Every successful Android CI build on `birdfall-gemini` is published as a permanent GitHub Release.

Each release must include:
- The installable, persistently signed Android APK.
- A source archive containing the Android project, backend code, project documentation, and original branded source archive.
- A documentation archive containing architecture, migration, backend, and build workflow documentation.
- Build metadata (version name/code, run number, commit, workflow URL).
- SHA-256 checksums for every published file.

Release tags use `birdfall-build-N` and are unique per GitHub Actions run. Existing releases must not be overwritten or deleted as part of routine development. GitHub Actions run artifacts are temporary convenience copies; GitHub Releases are the long-term download archive.

Signing keystore files, signing passwords, Gemini API keys, and private credentials must never be included in source archives or release assets. The persistent signing key remains in protected GitHub Actions repository secrets.
