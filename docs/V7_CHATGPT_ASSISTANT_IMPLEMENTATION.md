# Version 7 integration status

Base: Build 6 commit `e7c0c19018a8512ce711d8379cc6e02ee4886e59`
Development branch: `yaser-v7-development`

## Integrated code now present on this branch

### ChatGPT assistant
- Added a Settings entry and an in-app assistant screen.
- General-purpose chat uses the user's own OpenAI API key (BYOK), encrypted with Android Keystore. API billing is separate from a ChatGPT subscription; no shared developer key is embedded.
- Added local SQLite conversation history, previous-conversation navigation, and a new-conversation action. This is independent of ChatGPT account history and memories.
- Added Sign in with ChatGPT using loopback Authorization Code + PKCE, dynamic client registration, stable host ID, OIDC/JWKS signature validation, state/nonce checks, encrypted local token storage, account-bound reauthorization, and refresh-token rotation.
- Identity sign-in is kept separate from the optional plan-usage scopes. Plan tokens are used only for Telegram-specific tasks (currently summarizing user-selected Telegram messages) through the Responses API; arbitrary general chat stays on BYOK.
- Added separate, default-deny grants for selected Telegram chats, local-folder status, proxy-manager status, proxy hunting, and app-settings status.
- The user selects assistant-readable chats separately from proxy-hunter chats. The assistant loads up to 15 recent text messages per selected chat into the editable prompt field; the user must review and press Send before BYOK upload. Secret chats and no-forward/protected content are skipped.
- Added an allowlisted function-tool router: read proxy-pool status, scan only user-authorized proxy-hunter chats after explicit proxy-search intent, inspect standard Telegram media-folder status, and read a limited app-settings summary. No arbitrary code execution or unrestricted file access.
- Added explicit API-key removal, local SIWC disconnect, chat permission revocation, and global assistant permission/key cleanup.

### Automatic proxy manager and hunter
- Added a separate encrypted automatic candidate pool (capacity 50), distinct from the manual Telegram proxy list.
- Extracts Telegram proxy deep links, SOCKS5 URI/user-password forms, raw host:port, host:port:user:pass, and host:port:MTProto-secret text records. Attachments are not downloaded or executed.
- Added six preloaded public HTTPS text feeds plus user-configurable HTTPS sources (up to 20). Sources are size-limited to 512 KiB each, use bounded timeouts, reject HTTP redirects, and are parsed as text only. The manager refreshes configured feeds every 15 minutes while the app is foreground and proxy management or hunting is enabled.
- If Telegram proxy is disabled, public HTTPS source fetching uses the device's normal network (including any system VPN). If Telegram proxy is enabled, source fetching reuses only an unauthenticated SOCKS5 proxy; for MTProto, authenticated SOCKS5, or missing proxy settings, refresh fails closed instead of silently bypassing the configured Telegram proxy.
- Added user-selected channel/group scanning with a separate proxy-hunter allowlist. Scanning is incremental, persists per-chat cursors, processes up to 500 messages per chat per scan, skips secret and no-forward/protected chats, and never downloads attachments.
- Candidates are checked with Telegram's native `ConnectionsManager.checkProxy`, not a TCP-port-only test. Reserve checks run in batches of at most 10; healthy reserves are rechecked after two minutes. The active automatic proxy is checked every minute while foregrounded.
- A failed active proxy triggers failover to the fastest already-verified reserve. A candidate is quarantined after its first consecutive failure and removed after the second.
- Startup preflight restores a previously verified automatic proxy before push/account network activity, when the automatic proxy was enabled and still selected. Manual proxy selections and the user's manual list are preserved. Monitoring and hunting stop when the app backgrounds.
- Added UI for manual proxy-link input, HTTPS source management, selected-chat hunting, testing, activation, and stopping automatic management.

### Build 6 storage behavior retained
- Existing Build 6 public Telegram media paths and all-files-access flow remain the base.
- Automatic deletion of cached media remains disabled as implemented in Build 6.

## Still incomplete / not yet verified

- No compile, lint, unit test, instrumentation test, or device test has been run for this integration branch. No APK has been built.
- Telegram message attachments (TXT/JSON and other files) are not yet downloaded or parsed by the proxy hunter.
- The assistant's local-file tool currently reports standard Telegram folder status/counts only; it does not yet read file contents, PDFs, images, or media for model analysis.
- The assistant does not yet have streaming responses or a model selector. The general BYOK chat currently uses a fixed Chat Completions model.
- SIWC local disconnect removes stored credentials; a documented remote token-revocation call has not been added.
- Public proxy sources are untrusted. A successful native connectivity test does not prove the proxy operator is trustworthy or guarantee privacy.
- Public HTTPS source fetching through Telegram's MTProto proxy is not supported; use a system VPN/network or an unauthenticated SOCKS5 proxy for those feeds.
- Full end-to-end startup ordering, automatic failover timing, Telegram account variants, and storage behavior still require a single integrated build and real-device validation.

Do not publish this branch or distribute an APK as verified until the compile and device checks pass.
