# ADR 0009 — Fori: connected to every agent, a kept conversation, and voice on the phone

**Status:** Proposed (built on 2026-12-06; awaiting the project owner's review). Section 4 (voice on the phone) is **replaced by [ADR 0010](0010-fori-voice-calls-with-vapi.md)**: voice is now a Vapi call.

**Date:** 2026-12-06

## Context

- The chat screen (PR #427) shows Fori, the face of the Chatbot Agent (ARCHITECTURE.md §3.5, §8.5). The project owner asked for three things:
  1. Fori should "connect with all the agents so he can give the whole information";
  2. the conversation should stay in the app when the chat closes;
  3. "agent talk": speak to Fori and hear the answer.
- Constraints that do not change:
  - Agent tools are allowlisted and **read-only**, and no model gets write authority (§13).
  - The backend scopes every tool call to the logged-in user (§3.5).
  - Chats have short retention and can be deleted (§20).
  - Minimize what is sent to external providers (§13), and check CNDP obligations before real users.
- Before this ADR:
  - Fori could read subscriptions, renewals, value assessments, verified official prices, suggestions and totals.
  - It could not see the Discovery Agent's proposals waiting for review, or what the orchestrator ran.
  - It could not offer to start another agent.
  - The app forgot the conversation when the chat closed, although the backend kept it for 30 days.

## Decision

### 1. Fori reads every agent's work: two more read-only tools

| Tool | Reads | Agent behind it |
|---|---|---|
| `get_pending_discoveries` | The user's discovery candidates still `PENDING_USER_REVIEW`: merchant, plan, amount, currency, cycle, renewal date, quality. **No receipt quotes** (not needed to answer). | Discovery Agent |
| `get_agent_activity` | The user's last 10 `workflow_runs`: workflow, trigger, status, step, outcome, times. Each run also gets an `about`: the provider of a `PRICE_CHECK`, or the merchant proposed for a `RECEIPT`. | Orchestrator (Discovery, analyzers + value policy, Research, Gmail scan) |

- Both tools take the user from the session, like the other six tools. The prompt (`chat-prompt-v5`) names Fori as the face of the agents, so it gives the whole picture.
- `get_usage_summary` stays out until usage data exists.

### 1b. Fori talks about a topic only with its tool's result (found in live testing)

- **What happened:** asked for "the whole picture", the 20B model called only `get_subscriptions` and `get_financial_summary`. It then wrote:
  - "Spotify: good value": a value label, while the policy is not approved.
  - "Netflix: verified 99.00 MAD": the real verified price is 80.
  - "Keep Spotify": a suggestion Fortis never made.
- **Why the old checks missed it:** the amount check passed, because 99.00 is the user's own price.
- **The fix has two parts:**
  - The prompt (`chat-prompt-v5`) says to write about a topic only after calling its tool.
  - The AI service **refuses** such an answer (`UNGROUNDED_TOPIC`, so the user gets the fallback):
    - a value label without an approved `get_value_assessment` result (§19.9);
    - "official" without a `research_plan_options` result (§19.11);
    - a recommendation or suggestion without `get_recommendations`.
  - The patterns cover English, French and Arabic.
- The price tool's note now tells the model what to say for each check state. After a check that found nothing, Fori says so, and does not offer another check.

### 2. Fori can offer a button; only the user's tap starts an agent

An answer may carry `actions`. **Spring Boot chooses them by fixed rules from that answer's tool results** (`ChatAction.from`), never the model:

| Action | Rule | The app's tap does |
|---|---|---|
| `CHECK_OFFICIAL_PRICE` | `research_plan_options` returned `NOT_CHECKED`, `EXPIRED` or `FAILED` | `POST /v1/subscriptions/{id}/price-check` (existing rate limit and workflow), shows "the Research agent is checking…", polls, then asks Fori what was found |
| `REVIEW_DISCOVERIES` | `get_pending_discoveries` returned at least one proposal | opens the review screen |
| `ADD_RECEIPT` | `get_subscriptions` returned none | opens Add receipt |

- At most 3 actions per answer. A fallback answer has none.
- The tools stay read-only, and asking a question never starts a search (tested).
- This keeps §13 ("no model ever gets write authority") and the orchestrator's V1 rule (no automatic chain of jobs, §3.6): the user's tap is the gate.

### 3. The conversation is kept

- `GET /v1/chat/sessions/latest`:
  - Returns the user's most recent unexpired conversation: `sessionId`, `retentionUntil`, and the last 100 questions and answers, oldest first.
  - Each answer includes `toolsUsed` and `fallback`. `fallback` comes from the answer's `agent_runs` status, because a fallback's text is Fortis's fixed text.
  - When there is no conversation, it returns an empty object (`sessionId: null`).
- `DELETE /v1/chat/sessions/{id}`:
  - The app's **New chat** button calls it. It deletes the conversation and its messages now, and returns 204 (404 if the conversation is not the user's).
  - The `agent_runs` audit rows stay; they hold no text.
- Retention is unchanged: 30 days after the last message (`fortis.chat.retention`), deleted by `ChatRetentionJob`. The chat says so.
- Old answers come back **without** buttons, since their facts may be out of date. Fori stays at the top of the chat.

### 4. Voice stays on the phone (replaced by ADR 0010)

- **Listening:**
  - Uses the phone's own speech recognition (`expo-speech-recognition` 57.x) with `requiresOnDeviceRecognition: true`.
  - If the phone cannot recognise the language on the device (`supportsOnDeviceRecognition()` is false, or `language-not-supported`), voice is off and the chat says why.
  - **The voice is never sent to a server**: not to Fortis, not to Groq, not to Apple or Google recognition servers. Only the resulting text is sent, like a typed question.
  - The project owner chose this over sending audio to Groq Whisper (2026-12-06). That option would have added new personal data sent to a processor, which needs its own consent and CNDP review.
- **Speaking:** the phone's text-to-speech (`expo-speech`) reads an answer when the user taps the speaker icon. It reads answers automatically when the question was spoken, which makes a voice conversation.
- Languages: `en-US`, `fr-FR`, `ar-SA` (the widely installed Arabic model and voice).
- Permissions:
  - Microphone and speech recognition are asked only when the user first taps the mic, with the texts in `app.json`.
  - The mic is a native module that only exists in a **development build**. In Expo Go the mic button is hidden (`requireOptionalNativeModule` returns null) and the rest of the chat works.

## Consequences

- Answers can cover receipts waiting for review and the agents' recent work, and the user can act on them in one tap. Every write still goes through the existing endpoints, limits and workflows.
- One more read path into chat history (`latest`) and one user-triggered delete. Privacy export and erasure already cover chats.
- Testing voice input needs a development build (`npx expo run:ios`) and a device or simulator that supports on-device recognition for the language. Text-to-speech works in Expo Go.
- Contract changes:
  - `ApiChatReply.actions` and `ApiChatAction` (additive).
  - `ApiChatHistory`.
  - Prompt `chat-prompt-v5`.

## Tests

- Backend `ChatConnectedIntegrationTest` (real PostgreSQL):
  - History shown again with fallbacks.
  - Another user's or an expired conversation is never shown.
  - New chat deletes, and only the owner can delete.
  - Pending discoveries come without quotes, scoped to the user, with a review button.
  - Agent activity is scoped to the user, with `about`.
  - A price button by rule, and asking starts no search.
  - An add-receipt button when there are no subscriptions, and no buttons on a fallback.
- AI service:
  - The new tools are known, and are offered only when Spring Boot allows them.
  - The prompt says Fori cannot start an agent.
  - The invented answer seen live is refused.
  - Value labels, official prices and suggestions are each refused without their tool, in en/fr/ar; plain answers pass.
- Mobile:
  - Reducer: load, load failed, a question during loading kept, reset, buttons, used button removed, agent work line, one job at a time.
  - Voice helpers: on-device options, language tags, transcript, error messages, speakable text, no mic in Expo Go.
