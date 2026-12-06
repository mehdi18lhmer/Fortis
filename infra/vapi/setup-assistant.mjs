#!/usr/bin/env node
// Creates (or updates) the Vapi assistant "Fori" that the app calls (ADR 0010).
//
// Vapi only turns speech into text and back. The assistant's "model" is the Fortis backend
// (provider "custom-llm"): each spoken question goes to POST <FORTIS_PUBLIC_API_URL>/v1/voice/vapi/chat/completions,
// and the same Fori that answers typed questions answers it.
//
// Run from the repository root (Node 22+):
//   node --env-file=.env infra/vapi/setup-assistant.mjs            create or update in Vapi
//   node --env-file=.env infra/vapi/setup-assistant.mjs --dry-run  only print what would be sent
//
// Reads (never prints) these from the environment:
//   VAPI_PRIVATE_KEY              Vapi private API key. Only for this script; never in the app or the backend.
//   VAPI_CUSTOM_LLM_SECRET        the secret Vapi sends to the backend ("Authorization: Bearer ..."), at least 32 characters.
//                                 The backend reads the same variable. Make one: openssl rand -base64 32
//   FORTIS_PUBLIC_API_URL         the backend's public HTTPS address, e.g. https://xyz.trycloudflare.com
// Optional:
//   VAPI_ASSISTANT_ID             update this assistant instead of creating a new one
//   VAPI_CUSTOM_LLM_CREDENTIAL_ID update this credential (rotate the secret) instead of creating a new one
//   VAPI_VOICE_ID                 ElevenLabs voice id (default: a premade multilingual voice)

const API = "https://api.vapi.ai";
const dryRun = process.argv.includes("--dry-run");

function need(name) {
  const value = process.env[name]?.trim();
  if (!value) {
    console.error(`Missing ${name}. Put it in .env (see infra/vapi/README.md).`);
    process.exit(1);
  }
  return value;
}

const privateKey = dryRun ? process.env.VAPI_PRIVATE_KEY?.trim() ?? "" : need("VAPI_PRIVATE_KEY");
const secret = need("VAPI_CUSTOM_LLM_SECRET");
if (secret.length < 32) {
  console.error("VAPI_CUSTOM_LLM_SECRET must be at least 32 characters (openssl rand -base64 32).");
  process.exit(1);
}
const publicUrl = new URL(need("FORTIS_PUBLIC_API_URL"));
if (publicUrl.protocol !== "https:" || publicUrl.search || publicUrl.hash || publicUrl.username || publicUrl.password) {
  // Vapi refuses anything else: HTTPS, a public host, no query, no fragment, no credentials.
  console.error("FORTIS_PUBLIC_API_URL must be a plain https:// address (no query, fragment or credentials).");
  process.exit(1);
}
const base = publicUrl.href.replace(/\/+$/, "");

/** The assistant. The app overrides the transcriber language and the first message per call. */
function assistant(credentialId) {
  return {
    name: "Fori",
    firstMessage: "Hi, I'm Fori. What would you like to know about your subscriptions?",
    firstMessageMode: "assistant-speaks-first",
    model: {
      provider: "custom-llm",
      // Vapi adds /chat/completions; the backend accepts both paths.
      url: `${base}/v1/voice/vapi`,
      model: "fori",
      // Sends the assistant metadata (the app's one-call fortisVoiceToken) and the call on every request.
      metadataSendMode: "variable",
      // Fori can need up to ~45 s for a hard question; "One moment." streams back at once.
      timeoutSeconds: 60,
      messages: [{ role: "system", content: "Fori, the Fortis assistant. The Fortis backend writes every answer." }],
    },
    voice: {
      provider: "11labs",
      voiceId: process.env.VAPI_VOICE_ID?.trim() || "21m00Tcm4TlvDq8ikWAM",
      // Fast, and speaks English, French and Arabic.
      model: "eleven_flash_v2_5",
    },
    transcriber: { provider: "deepgram", model: "nova-3", language: "en" },
    maxDurationSeconds: 600,
    backgroundDenoisingEnabled: true,
    // No recording of the user's voice (ADR 0010). Also turn on Zero Data Retention in the Vapi dashboard.
    artifactPlan: { recordingEnabled: false },
    ...(credentialId ? { credentialIds: [credentialId] } : {}),
  };
}

async function vapi(method, path, body) {
  const response = await fetch(`${API}${path}`, {
    method,
    headers: { Authorization: `Bearer ${privateKey}`, "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  const text = await response.text();
  if (!response.ok) {
    // Vapi's error message only: the request (with the secret) is never printed.
    console.error(`Vapi ${method} ${path} failed: HTTP ${response.status} ${text.slice(0, 500)}`);
    process.exit(1);
  }
  return JSON.parse(text);
}

if (dryRun) {
  console.log("Would send this assistant (the secret goes only in the custom-llm credential):");
  console.log(JSON.stringify(assistant("<custom-llm credential id>"), null, 2));
  process.exit(0);
}

// 1. The custom-llm credential: Vapi sends its apiKey to the backend as "Authorization: Bearer <apiKey>".
const credentialBody = { provider: "custom-llm", apiKey: secret, name: "fortis-backend" };
const existingCredential = process.env.VAPI_CUSTOM_LLM_CREDENTIAL_ID?.trim();
const credential = existingCredential
  ? await vapi("PATCH", `/credential/${encodeURIComponent(existingCredential)}`, credentialBody)
  : await vapi("POST", "/credential", credentialBody);

// 2. The assistant.
const existingAssistant = process.env.VAPI_ASSISTANT_ID?.trim();
const created = existingAssistant
  ? await vapi("PATCH", `/assistant/${encodeURIComponent(existingAssistant)}`, assistant(credential.id))
  : await vapi("POST", "/assistant", assistant(credential.id));

console.log(`Fori is ready in Vapi.
Add these lines:
  .env                VAPI_ASSISTANT_ID=${created.id}
  .env                VAPI_CUSTOM_LLM_CREDENTIAL_ID=${credential.id}
  mobile/.env         EXPO_PUBLIC_VAPI_ASSISTANT_ID=${created.id}
  mobile/.env         EXPO_PUBLIC_VAPI_PUBLIC_KEY=<your Vapi PUBLIC key>
Then turn on Zero Data Retention in the Vapi dashboard (Organization settings).`);
