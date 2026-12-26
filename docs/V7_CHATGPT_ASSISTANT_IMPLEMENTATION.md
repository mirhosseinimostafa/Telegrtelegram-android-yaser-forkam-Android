# Version 7 — ChatGPT assistant integration

## Scope
Build an in-app assistant for this Telegram-derived Android client. The assistant is opt-in, user-controlled, and isolated from Telegram's native messaging/network stack.

## Authentication and inference modes
1. Implement the documented open-source Sign in with ChatGPT (SIWC) flow:
   - Stable per-installation host UUID; browser authorization; state, nonce, and PKCE S256; documented HTTP loopback callback.
   - Persist the issued client ID per verified account; never persist `dynamic_agent_client` as the issued ID.
   - Validate ID-token signature/JWKS, issuer, audience, expiry, nonce, and subject before accepting a profile.
   - Request plan-use scopes only with explicit consent; enable plan inference only if the returned grants include `chatgpt.tokens.use.direct`.
   - Keep access/refresh credentials local and encrypted with Android Keystore-backed storage. Never log, export, sync, or commit credentials.
   - Provide disconnect, account switch, consent status, and usage-management controls.
2. SIWC plan usage is limited to relevant functionality in this connected app. Do not expose the plan token as a general-purpose API, proxy it to unrelated tools/users, pool it, or resell it.
3. For unrestricted general-purpose chat across arbitrary topics, provide a separate OpenAI API mode using the user's own API key or a user-controlled backend. Clearly disclose separate API billing. Never embed a shared developer key in the APK.
4. Do not claim or implement access to the user's ChatGPT conversation history or memories: SIWC does not grant that access. Maintain the Telegram app assistant's own local conversation history.

## Assistant permissions
- Separate permission toggles and confirmation gates for selected Telegram chats/messages, local files, proxy manager, proxy hunter, and app settings.
- Default deny. The user selects chats/messages or a bounded scope; never upload all Telegram conversations by default.
- Destructive or externally visible operations require final confirmation.
- Provide a permission/activity log and a global disconnect/revoke control.
- Requests must originate from the authenticated user's own activity. Background automation requires express consent and must remain user-controlled.

## Android implementation plan
1. Inspect the exact Build 6 baseline and module configuration.
2. Add an isolated assistant package: account profiles, secure credential storage, authorization, model requests, local history, and permission-gated Telegram tools.
3. Implement OAuth callback lifecycle and secure token storage; test PKCE/state/nonce, token expiry/refresh, account isolation, and revocation.
4. Add native assistant and settings screens without changing Telegram message transport.
5. Add streaming model responses and safe allowlisted tool routing. Validate arguments; require user confirmation for sensitive actions.
6. Add API-key mode separately, with encrypted local storage and clear billing disclosure.
7. Run compile, unit, lint, and security checks; only then produce one integrated APK for device testing.

## Non-goals
- No scraping or importing ChatGPT account conversations/memories.
- No password, cookie, or browser-session extraction.
- No server-side storage of SIWC tokens.
- No sharing, pooling, or reselling of one user's plan usage.
- No APK build until integrated implementation and checks are complete.

## Primary references
- OpenAI cookbook: https://developers.openai.com/cookbook/articles/sign-in-with-chatgpt
- SIWC open-source registration: https://developers.openai.com/siwc/token-sharing-open-source/sign-in
- SIWC terms: https://openai.com/policies/sign-in-with-chatgpt-terms/
