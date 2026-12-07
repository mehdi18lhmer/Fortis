# Talking to Fori with Vapi (ADR 0010)

Vapi turns the user's speech into text and Fori's answers into speech. The answers come from the Fortis backend, through the same chat as typed questions. See [ADR 0010](../../docs/adr/0010-fori-voice-calls-with-vapi.md).

## 1. Secrets

| Where | Variable | What |
|---|---|---|
| `.env` (root) | `VAPI_PRIVATE_KEY` | Vapi **private** key. Only `setup-assistant.mjs` uses it. |
| `.env` (root) | `VAPI_CUSTOM_LLM_SECRET` | A new random secret: `openssl rand -base64 32`. Vapi sends it to the backend; the backend checks it. |
| `.env` (root) | `FORTIS_PUBLIC_API_URL` | The backend's public HTTPS address (step 2). |
| `mobile/.env` | `EXPO_PUBLIC_VAPI_PUBLIC_KEY` | Vapi **public** key (safe in the app). |
| `mobile/.env` | `EXPO_PUBLIC_VAPI_ASSISTANT_ID` | Printed by the setup script. |

Never commit any of them.

## 2. A public address for the backend

Vapi's servers must reach the backend over HTTPS. Locally, use a tunnel:

```sh
cloudflared tunnel --url http://localhost:8080   # prints https://<name>.trycloudflare.com
```

Put that address in `FORTIS_PUBLIC_API_URL`. A quick tunnel's address changes each time, so run the setup script again with `VAPI_ASSISTANT_ID` set.

## 3. Create the assistant

```sh
node --env-file=.env infra/vapi/setup-assistant.mjs --dry-run   # shows what would be sent
node --env-file=.env infra/vapi/setup-assistant.mjs
```

The script prints the ids to add to `.env` and `mobile/.env`.

Then, in the Vapi dashboard, turn on **Zero Data Retention**. Without it, Vapi keeps transcripts and call logs. Recording is already off in the assistant.

## 4. Run

- Backend: the `dev` profile turns voice on (`fortis.voice.enabled=true`). It reads `VAPI_CUSTOM_LLM_SECRET` from `.env`.
- App: voice needs a **development build** (`cd mobile && npx expo run:ios`), because Vapi uses native WebRTC. In Expo Go the call button is hidden.
- In the chat, tap the call button. The first time, the app asks for consent to send your voice to Vapi.
