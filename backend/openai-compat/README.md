# OpenAI-style Gemini compatibility prototype

This is a development-only adapter experiment. It exposes a small subset of the OpenAI Chat Completions HTTP shape and translates ordinary text messages to Google's Gemini `generateContent` API.

## Scope

- `POST /v1/chat/completions`: non-streaming text requests only.
- Maps system/developer, user and assistant messages to Gemini roles.
- Returns a minimal OpenAI-style `chat.completion` response.
- Gemini credentials are read from the server environment as `GEMINI_API_KEY`; they are never sent by the Android client.

## Explicit limitations

This does **not** impersonate ChatGPT, provide ChatGPT OAuth/Plus entitlements, or implement OpenAI's private Realtime/WebRTC/Skydive signaling protocol. It does not yet support streaming, images/video, audio, function/tool calling, conversation state, token-accurate usage reporting, or native Android device actions. It is not wired into the Android app.

## Run locally

Requires Node.js 20+.

```sh
GEMINI_API_KEY='your-key' node server.mjs
```

The key is a local environment variable for development only. Do not commit it, put it in an APK, or paste it into chat. For production, use a protected backend secret store and authenticated clients.

Set `GEMINI_MODEL` to a currently available Gemini model if needed. Default: `gemini-2.5-flash`.

## Test

```sh
node --test server.test.mjs
```

The tests use a mocked Gemini upstream. Passing tests verify request/response translation only; they do not prove live Google API access or Android integration.
