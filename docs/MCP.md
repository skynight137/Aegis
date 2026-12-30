# MCP server (fork feature)

This fork adds an MCP (Model Context Protocol) server to Aegis so an
agent can fetch one-time codes from the phone, under the owner's
control. Everything else is upstream Aegis; see
[MCP-UPSTREAM.md](MCP-UPSTREAM.md) for how the fork follows upstream.

## Install

- **Dev (trial):** the rolling `dev` prerelease on this repo's
  Releases page, asset `Aegis-dev.apk` (+ `.sha256`, `update.json`).
  The asset name is stable, so Obtainium can track it. Every push to
  `feat/mcp` replaces it.
- **Official:** `v<upstream>-mcp.N` releases, asset
  `Aegis-<tag>.apk`, published manually after device testing.

The app installs **beside** the original Aegis
(`applicationId com.beemdevelopment.aegis.mcp`, same display name and
icon). Vaults are separate; import your existing vault backup or
Google Authenticator export QR codes to move accounts over. The vault
format is unchanged, so backups stay compatible in both directions.

## Turning MCP on

Settings → **MCP server**:

1. Toggle MCP on. A foreground service starts and a persistent
   notification shows the port, vault lock state and a Stop action.
   MCP is **OFF by default**; while off there is no server and no
   network traffic.
2. Port defaults to **8933** (configurable, 1024–65535). The server
   binds `0.0.0.0`, so reach it over LAN or Tailscale:
   `http://<phone-ip>:8933/mcp`.
3. Pairing token: the token is **never displayed as text**. Use
   **Copy** or show the **QR** (JSON payload with port + token) to
   hand it to the agent client. **Regenerate** invalidates the old
   token immediately. Every request needs
   `Authorization: Bearer <token>`; without it the server answers 401.
   The screen shows the app version, a short token **fingerprint**
   (8 hex of SHA-256, not the token) and when the token last changed;
   the fingerprint must change after Regenerate. **Test connection**
   calls the server on localhost with the stored token and reports
   OK / 401 / port dead. On 401 it shows the stored fingerprint next
   to the server fingerprint: different values mean another install,
   clone or profile is serving the port. The audit log records the
   same presented/stored fingerprints on auth failures.

## Scope: which accounts an agent may touch

Per account, in the MCP settings scope picker (with search and
select all/none/invert):

- **never** (default, also for accounts added later) — invisible to
  the agent, `get_code` refused.
- **auto** — the agent can fetch codes without asking. Treat this as
  turning 2FA into 1FA for that account; use it only where that is
  acceptable.
- **approval** — each `get_code` raises a high-priority notification
  on the phone with Approve/Deny; the request waits up to 60 s.
  Deny or timeout refuses the code. HOTP accounts always need
  approval, because fetching a code consumes the counter.

## Tools

Exactly three; there is no seed, export, QR, add or delete tool, and
accounts can only be added by the human in the app:

| Tool | Returns |
|---|---|
| `list_accounts` | id (UUID), issuer, name, type of scoped accounts |
| `search_accounts(query)` | same, filtered |
| `get_code(account_id)` | current code + `expires_in_seconds` |

Locked vault refuses every tool with `vault_locked` — there is no
bypass, and auto-lock is not weakened. If auto-lock on minimize is
on, background requests are refused until you unlock again.
`get_code` is rate limited to once per 5 s per account.
Steam/mOTP/Yandex codes are refused with `unsupported_type` in v1.

## Caller timeout (approval accounts)

The server-side approval wait is 60 s: if nobody taps Approve or Deny
in that window, `get_code` returns a clean `approval_timeout` error
and no code is generated. A client-side timeout is optional, but if
the MCP client sets one it must be **longer than 60 s** — at least
**90 s** is recommended for `approval` accounts, to leave room for
the human to reach the phone. A shorter client timeout (30 s is a
common default) aborts the request before approval can happen, and
the caller sees a transport error instead of `approval_timeout`.
`auto` and `never` accounts answer immediately and need no special
timeout.

## Audit log

Every MCP call is recorded in a separate audit log (time, tool,
account, outcome — never the code, seed or token), viewable in MCP
settings and exportable to a file.

## Security notes

- The pairing token is stored in app-private preferences that are
  excluded from Android cloud backup and device transfer.
- Anyone with the token **and** network reach to the phone can fetch
  codes for `auto` accounts while the vault is unlocked. Keep the
  port on LAN/Tailscale only, never expose it to the internet, and
  regenerate the token if it may have leaked.
- Scope, approval mode and the audit log live outside the vault,
  keyed by entry UUID; changing them never modifies vault data.
