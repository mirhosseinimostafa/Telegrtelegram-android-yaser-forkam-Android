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


## Version 7 implementation status

### Implemented on the development branch
- `ChatGPTSecureStore`: per-installation host ID and AES/GCM credentials encrypted with Android Keystore.
- `ChatGPTAssistantPermissions`: default-deny capability grants and selected-dialog allowlist.
- `ChatGPTConversationStore`: separate local SQLite history, bounded reads, per-conversation deletion, and explicit full-history deletion. This is not ChatGPT account history.
- `TelegramProxyExtractor`: parses Telegram proxy deep links and plain host:port candidates from text. It does not fetch attachments, connect to hosts, or activate proxies.
- `ProxyPoolRepository`: persistent automatic candidate pool, separate from the manual proxy list, capacity-limited, with measured availability and two-failure quarantine/removal policy.

### Not yet integrated or verified
- These classes are foundations; UI entry points, OAuth registration/callback/token validation/refresh/revocation, model transport and streaming, permission-enforced tool routing, message/source scanning, native proxy health-check scheduling, startup preflight, and end-to-end tests remain to be implemented.
- No APK has been built from this branch. No compile or device test has been claimed.


## Additional integration work completed

- Added a Settings entry for the in-app assistant and automatic proxy manager.
- Added an assistant chat screen backed by the local SQLite conversation store and the user's own OpenAI API key. The key is encrypted with Android Keystore. This is a separate API-billing mode; it is not Sign in with ChatGPT and does not consume a ChatGPT subscription.
- Added a proxy-pool screen for foreground native Telegram proxy checks, explicit activation of the best healthy candidate, and user-pasted Telegram proxy links / host:port candidates.
- Connected proxy-link extraction to the encrypted automatic pool and Telegram's native `ConnectionsManager.checkProxy` health check.
- Automatic proxy credentials are encrypted at rest. The automatic pool remains separate from the user's manual proxy list.
- Message ingestion now requires both the selected-dialog allowlist and the explicit proxy-hunter capability.

## Still outstanding before an integrated release build

- The assistant does not yet implement SIWC OAuth, token refresh/revocation, or subscription-plan inference.
- The assistant screen currently uses a non-streaming API-key request. Streaming, model selection, API-key removal UI, and richer conversation-history navigation remain.
- No Telegram message/channel scanner currently calls the authorized ingestion method. Chat selection UI and bounded incremental scanning must be wired before proxy hunting can discover items automatically. Users can currently paste proxy links manually into the pool screen.
- Proxy pool checks are user-triggered from the foreground screen. The periodic active-proxy monitor, automatic failover/hysteresis, 50-item reserve refill, and startup preflight before any Telegram network request remain outstanding.
- No compile, lint, unit test, or device test has been run for these new integration commits. Do not publish or distribute this branch as a verified APK yet.
