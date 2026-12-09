# AI jobs ("Do with AI")

## Is a backend needed? No.

Jobs run on the phone. `AgentWorker`, a WorkManager job with a foreground notification, drives `AgentRunner`,
which calls the provider's API directly over HTTPS with your key. Spillway has no server, no account and no
telemetry.

What this costs you:
- A job only makes progress while Android lets the app run. Long jobs survive process death and resume, because
  every step is persisted first, but a phone that is off makes no progress.
- There are no push callbacks from providers. Nothing in the current tools needs them.
- If you later wanted jobs to continue while the phone is off, or a shared approval inbox across devices, *that*
  would need a backend. It isn't needed for anything described here.

## Providers and billing

| Provider | API | Web search | Key |
|---|---|---|---|
| Anthropic (Claude) | Official Java SDK 3.18.0, Messages API; default model id `claude-opus-5-5` (editable) | Anthropic's server-side `web_search` tool (max 5 uses per turn) | `x-api-key` / Bearer, from the Keystore |
| OpenAI | Responses API, `store: false` (stateless; the conversation is replayed from the phone) | Built-in `web_search` tool | Bearer |
| xAI | Chat Completions at `https://api.x.ai/v1` | Spillway's `web_search` tool via the Brave Search API, if you add a Brave key | Bearer |
| OpenAI-compatible | Chat Completions at your `https://…/v1` | Same as xAI | Bearer |

- **Billing source is always shown**: on the "Do with AI" sheet, the job screen and the provider list. For
  example: "API key – billed per use by Anthropic".
- **No silent fallback.** Jobs are bound to one provider id. If its key is missing or the provider is removed,
  the job fails with that reason. It never switches to another provider (tested:
  `missing provider fails without falling back to another one`).
- **Anthropic refusal fallback** (on by default, switch in AI providers). Requests carry
  `anthropic-beta: server-side-fallback-2026-07-01` and `"fallbacks": "default"`. If Claude declines, Anthropic
  may answer with another of *its own* models under the same key and billing. This is disclosed in the privacy
  notice. It never involves another vendor.

### Subscriptions (Claude Pro/Max, ChatGPT Plus/Pro, SuperGrok)

Spillway uses API keys only. It never scrapes cookies or sessions, and never uses undocumented endpoints.

- **Anthropic**: Anthropic's terms don't permit OAuth tokens from Free, Pro or Max accounts in other products, and
  don't allow third-party apps to offer claude.ai login. So the only option is an API key from the Claude Console.
  (Sources: Anthropic's legal and compliance docs for Claude Code, and press coverage of the 2026 enforcement.)
- **OpenAI**: "Sign in with ChatGPT" now lets some third-party apps use a Plus or Pro plan. OpenAI's developer docs
  describe it as a limited trial for selected partners, plus an open-source developer flow. It needs OpenAI's
  OAuth scopes for the Responses API. **It is not implemented in this build.** It couldn't be verified end to end
  from the build environment, and a guessed OAuth flow would be an invented login. If you want it, it's the
  most realistic subscription path: see OpenAI's help article "Sign in with ChatGPT" and the developer docs.
- **xAI**: most sources describe API billing as separate from SuperGrok and X Premium. One third-party tool
  (Warp) documents connecting a SuperGrok subscription, but xAI's own pages couldn't be checked. Not implemented;
  API key only.

## What leaves the phone

Before the **first** delegation to each provider, the user sees a notice generated from the real configuration
(`core/.../agent/PrivacyDisclosure.kt`). It can be reopened from any job ("Data").

- **Sent**: the task title, notes and the words you spoke for it; your answers to the AI's questions; tool
  results (pages read, calendar entries in the requested range, drafts); and contact details only for a message
  you're sending.
- **Never sent**: API keys (only in the auth header), card numbers, passwords, gift-card redemption codes
  (`Redactor` strips them from briefs, tool results, summaries and logs), other tasks, recordings, your contact
  list.

## Permissions: model output can't grant them

`AgentPolicy` is written only by the **AI permissions** screen. No tool, prompt or model output path can change it.

| Connection | Options | Default |
|---|---|---|
| Research (search + fetch) | Allowed / Off | Allowed |
| Calendar (create events) | Allowed / Ask each time / Off | Ask each time |
| Messages | Ask each time / Allowed to listed recipients / Off (drafts only) | Ask each time |
| Purchases | Off, or on with per-merchant rules (max total, max orders per period) | Off |

Anything outside a rule produces an **approval card** with the exact fields: recipient and full text, event times,
merchant, items, total and fees. The approval is keyed to the action's idempotency key: a hash of the tool name and
canonicalised arguments. If the model changes one character of the message after you approved it, that is a
different action and needs a new approval (tested). A model that claims "the user already approved this" gets
nowhere (tested: `model output cannot grant itself permission`).

`fetch_url` refuses `localhost` and private IPv4 ranges.

## Durable jobs

States: **Queued → Working → Needs input → Completed / Failed / Cancelled.**

- Every turn is saved before the next one starts. The worker can be killed at any point.
- Reminders for the task **pause** while the AI works. They resume when it needs you, fails, is cancelled, or
  finishes without verification.
- **Write-ahead ledger.** Before a side effect, an `ActionRecord(PENDING)` is stored under the idempotency key.
  - On retry, a SUCCEEDED action returns its stored result without running again, so a crash can't send twice.
  - An action left PENDING or UNKNOWN is **reconciled** where possible. For example, a calendar event is looked up
    by `UID_2445` = the idempotency key. Otherwise **you are asked** whether it happened. It is never blindly
    retried.
- Retryable provider errors (429, 5xx, network) back off exponentially, up to 6 attempts, then the job fails
  honestly. 401/403 fails immediately.
- There's a hard limit of 24 model turns per job.

## Completion requires evidence

`complete_task` is checked against the ledger. References the model lists must have come from tools in this job.

| Outcome | Verified only when | Otherwise reported as |
|---|---|---|
| Message | The messaging service confirmed the send, **or** you confirmed you pressed send | "Draft prepared – not sent" |
| Calendar event | The event was created **and read back** | Not completed |
| Purchase | You confirmed the order with its reference | "Order prepared – not placed" |
| Research plan | An artifact with source links, based on research in this job | Not completed |
| Generic | Never verified automatically | "Finished by the AI – please check and mark done" |

The task is marked done only for a verified result. Otherwise it comes back to you.

## Worked examples

**"Plan a date in Budapest on Saturday"**: research plan.
1. `read_preferences`: home city, budget, interests, dietary needs.
2. Web search (provider-native or Brave), then `fetch_url` on venue pages to check opening hours and Saturday
   availability.
3. If enabled, `read_calendar` for Saturday to avoid clashes.
4. If something is ambiguous ("which Saturday?", "budget?"), `ask_user`: the job shows *Needs you* and the
   reminder comes back.
5. `complete_task` with an itinerary artifact and its source links, giving "Plan ready (no calendar changes)".
   Optionally `create_calendar_event`, which asks for approval by default, then is verified by reading it back:
   "Plan ready, calendar updated".

**"Text Anna that I'll be 10 minutes late"**: message.
- `find_contact("Anna")`. If there are two Annas, the AI is instructed to `ask_user` rather than guess.
- With direct SMS off (the default): `hand_off_message` opens your Messages app with the text filled in. You press
  send, then answer "Did you send it?" in Spillway. Yes gives "Message sent (you confirmed)". No gives an honest
  failure.
- With direct SMS on: an approval card shows the exact recipient number and text, then `send_sms`. It counts as
  sent only when Android reports the SMS as sent. If that report never arrives, the result is UNKNOWN and you're
  asked. It is never re-sent automatically.
- If only `draft_message` ran, the result reads **"Draft prepared – not sent"**.

**"Order two €20 gift cards for the team"**: purchase.
- `prepare_order` (no side effect) records the exact merchant, items, total and delivery.
- `checkout_order`: needs approval unless a merchant rule covers it, and **never pays**. It gives you the
  merchant's own `https://` checkout link. You pay there and enter the order number.
- Result: **"Ordered (#1234) – delivery not yet confirmed"**. Ordered, delivered and redeemed are different facts.
  Spillway can only know the first (from you), so it never claims delivery or redemption. Redemption codes are
  stripped from anything sent to the AI and from logs.

## Secrets

- API keys and the Brave key are AES-GCM encrypted with a non-exportable Android Keystore key (`SecretStore`).
  Only the last four characters are kept as a hint for the UI.
- Keys go only into the auth header. They're never in prompts, job JSON, the ledger or logs.
- `android:allowBackup="false"`, so keys and jobs aren't included in cloud backups.

## Play Store note

`SEND_SMS` is a restricted permission on Google Play: only default SMS apps, or approved exceptions, may request
it. For a personal debug or release APK this doesn't matter. For a Play release, remove `SEND_SMS` and the
`send_sms` tool; hand-off still works.
