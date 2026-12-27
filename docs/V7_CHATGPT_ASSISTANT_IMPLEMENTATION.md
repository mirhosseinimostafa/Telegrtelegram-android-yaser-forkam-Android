# Version 7 integration status

Base: Build 6 commit `e7c0c19018a8512ce711d8379cc6e02ee4886e59`
Development branch: `yaser-v7-development`

## Integrated code present on this branch

### ChatGPT assistant
- Added a Settings entry and an in-app assistant screen.
- General-purpose chat uses the user's own OpenAI API key (BYOK), encrypted with Android Keystore. API billing is separate from a ChatGPT subscription; no shared developer key is embedded.
- Added local SQLite conversation history, previous-conversation navigation, and a new-conversation action. This is independent of ChatGPT account history and memories.
- General BYOK chat now loads the account's available text/chat models from `/v1/models`, offers a model picker, streams Chat Completions output, and assembles streamed function-tool calls before executing the allowlisted tools.
- Added Sign in with ChatGPT using loopback Authorization Code + PKCE, dynamic client registration, stable host ID, OIDC/JWKS signature validation, state/nonce checks, and encrypted local token storage.
- The issued dynamic client ID is persisted before token exchange so a failed/expired one-time code can be retried without creating another registration. Reauthorization reuses the saved registration and verified identity.
- Sign-out discovers the published OIDC revocation endpoint, attempts to revoke the renewable refresh-token session with bounded retries, clears local renewable credentials, and retains the registration mapping for reauthorization. The UI distinguishes confirmed remote revocation from local-only cleanup.
- Identity sign-in is separate from optional plan-usage scopes. Plan tokens are used only for user-selected Telegram tasks through the public Responses API; the client fetches the account's visible model catalog, offers a model picker, sends `store:false` and `stream:true`, and accepts success only after `response.completed`. Arbitrary general chat remains on BYOK.
- Added separate, default-deny grants for selected Telegram chats, local-folder status, proxy-manager status, proxy hunting, and app-settings status.
- The user selects assistant-readable chats separately from proxy-hunter chats. The assistant loads up to 15 recent text messages per selected chat into the editable prompt field; the user must review and press Send before BYOK upload. Secret chats and no-forward/protected content are skipped.
- Chat-read permission is checked again at asynchronous boundaries. Changing the assistant chat allowlist invalidates previously loaded chat text and removes it from the request field.
- Added an allowlisted function-tool router: read proxy-pool status, scan only user-authorized proxy-hunter chats after explicit proxy-search intent, inspect standard Telegram media-folder status, and read a limited app-settings summary. No arbitrary code execution or unrestricted file access.

### Automatic proxy manager and hunter
- Added a separate encrypted automatic candidate pool (capacity 50), distinct from the manual Telegram proxy list.
- The pool targets 15 verified healthy entries in total: one active Telegram proxy and up to 14 ready reserves. Telegram uses one active proxy connection at a time; the remaining entries are standby candidates, not 15 simultaneous active connections.
- Extracts Telegram proxy deep links, SOCKS5 URI/user-password forms, raw host:port, host:port:user:pass, and host:port:MTProto-secret text records. Attachments are not downloaded or executed.
- Added six preloaded public HTTPS text feeds plus user-configurable HTTPS sources (up to 20). Sources are size-limited to 512 KiB each, use bounded timeouts, reject HTTP redirects, and are parsed as text only. The manager refreshes configured feeds every 15 minutes while the app is foreground and proxy management or hunting is enabled.
- If Telegram proxy is disabled, public HTTPS source fetching uses the device's normal network (including any system VPN). If the persisted Telegram proxy toggle is enabled, source fetching requires a valid active unauthenticated SOCKS5 proxy; missing settings, MTProto, and authenticated SOCKS5 fail closed instead of silently bypassing the configured Telegram proxy.
- Added user-selected channel/group scanning with a separate proxy-hunter allowlist. Scanning is incremental, persists per-chat cursors, processes up to 200 messages per chat per scan (two 100-message pages), skips secret and no-forward/protected chats, and never downloads attachments.
- Candidates are checked with Telegram's native `ConnectionsManager.checkProxy`, not a TCP-port-only test. Reserve checks run in batches of at most 10; healthy reserves are rechecked after two minutes. The active automatic proxy is checked every minute while foregrounded.
- New candidates are tested until the 15-healthy-entry target is reached; previously failed entries are rechecked to confirm or clear quarantine. A failed active proxy triggers failover to the fastest already-verified reserve. A candidate is quarantined after its first consecutive failure and removed after the second.
- Stopping automatic rotation no longer stops the independently authorized foreground proxy hunter. Monitoring and hunting stop when the app backgrounds.
- Startup preflight restores a previously verified automatic proxy after native libraries load and before push-service startup. Manual proxy selections and the user's manual list are preserved.
- Added UI for manual proxy-link input, HTTPS source management, selected-chat hunting, testing, activation, and stopping automatic management.

### Telegram media path recovery
- Build 6 public Telegram media paths and the all-files-access flow remain the base; automatic cache deletion remains disabled.
- When a previously indexed file's original path is missing, `FilePathDatabase` checks the standard destinations `Pictures/Telegram`, `Movies/Telegram`, `Music/Telegram`, `Documents/Telegram`, and `Download/Telegram`, plus legacy Telegram media folders.
- If exactly one same-name file is found, the existing document-ID path mapping is updated to that location. Ambiguous filenames are not guessed. The app does not copy or migrate the file.
- Recovery is on-demand when Telegram resolves the indexed file path; it is not a full background storage scan. Files moved to arbitrary folders outside the known destinations are not automatically discovered.

## Still incomplete / not yet verified

- The latest corrected branch build is being verified by GitHub Actions. Build 8 compiled successfully before these corrections, but that result does not validate the current source.
- No lint, unit, instrumentation, or real-device tests have yet confirmed sign-in, model requests, streamed tool calls, proxy failover, media-path recovery, or storage permissions.
- Telegram message attachments (TXT/JSON and other files) are not yet downloaded or parsed by the proxy hunter.
- The assistant's local-file tool currently reports standard Telegram folder status/counts only; it does not yet read file contents, PDFs, images, or media for model analysis.
- The SIWC UI currently focuses on one active/saved registration rather than a full multi-account picker. ChatGPT history and memory are not exposed by SIWC.
- Public proxy sources are untrusted. A successful native connectivity test does not prove the proxy operator is trustworthy or guarantee privacy.
- Public HTTPS source fetching through Telegram's MTProto proxy is not supported; use a system VPN/network or an unauthenticated SOCKS5 proxy for those feeds.

Do not publish this branch or distribute an APK as verified until the corrected compile and real-device checks pass.
