# MCP fork — upstream follow strategy

This fork adds MCP (Model Context Protocol) support for agents on top of
Aegis, while staying close to upstream so fixes keep flowing in.

## Branches

- `master` — exact mirror of upstream `beemdevelopment/Aegis`. Never
  commit here directly; only fast-forward from upstream.
- `feat/mcp` — the product branch. All MCP work and all releases live
  here. Release versions follow upstream, e.g. `v3.4.3-mcp.1`.

## Following upstream (manual)

1. On each upstream release: fetch upstream, fast-forward `master`,
   then merge `master` into `feat/mcp` (merge, not rebase, so resolved
   conflicts are not replayed).
2. Between releases: nothing. Xi's decision (2026-12-30): the
   upstream part follows upstream as-is, we do not cherry-pick
   unmerged upstream fix PRs, and this fork only adds MCP. Upstream
   fixes — including crash fixes in import paths — arrive through
   the release merge in step 1, not through our own patches. This
   keeps the diff to upstream minimal and merge conflicts rare.
3. A weekly CI trial merge
   (`.github/workflows/mcp-upstream-trial.yml`, Mondays + manual
   dispatch) merges upstream `master` into `feat/mcp` inside the
   runner only — nothing is pushed, neither branch changes — then
   runs unit tests + `assembleDebug` on the merged tree. Conflicts
   fail the job with the conflicting file list; the job summary also
   reports how many commits upstream is ahead of our `master` and
   whether the latest upstream release is already in `feat/mcp`.
   This is the early-warning mechanism for sync conflicts, so they
   surface weekly instead of at release time. Limitation: GitHub
   only runs `schedule` and `workflow_dispatch` triggers from the
   default branch, and our default branch is `master`, the
   untouchable upstream mirror, so the cron and dispatch are inert
   for now (same class as Dependabot below; dispatch verified 404
   on 2026-12-30). Working trigger today: push to `feat/mcp`
   touching the workflow file. No issue is created automatically.

## Rules that keep merges cheap

- All MCP code lives in a new package (`.../mcp/`), new files only:
  server, tools, scope picker, approval, audit log.
- Upstream files are touched only at small seam points, listed below.
  On every sync, check these files first.
- The vault format is never changed. MCP scope, approval mode and
  audit log live in a separate config keyed by entry UUID, so Aegis
  backups stay compatible in both directions.
- No reformatting, no renames, no independent dependency upgrades.
  Library versions follow upstream.
- MCP is OFF by default. While OFF there is no server and no network;
  behaviour matches upstream Aegis.
- Display name and icon follow upstream unchanged. Only
  `applicationId` differs (`com.beemdevelopment.aegis.mcp`, debug
  builds add `.debug`) so this build installs beside the original
  Aegis instead of conflicting with it. The FileProvider authority
  follows the applicationId for the same reason.

## Upstream files touched by feat/mcp

| File | Change |
|---|---|
| `app/build.gradle` | `applicationId` + FileProvider authority get the `.mcp` suffix; env-only release signing (`KEYSTORE_PATH`/`STORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD`, unsigned when unset) and `APP_VERSION_CODE`/`APP_VERSION_NAME` env override with upstream values as fallback |
| `.github/workflows/mcp-dev.yml` | rolling signed `dev` prerelease on `feat/mcp` push (new file) |
| `.github/workflows/mcp-release.yml` | manual-only official release `v<upstream>-mcp.N` (new file; Latest only on Xi's word) |
| `docs/MCP.md` | MCP user docs: install, pairing, scope, approval, audit (new file) |
| `app/proguard-rules.pro` | keep `McpPreferencesFragment` (referenced only by class name from `preferences.xml`; R8 shrank it away in the first signed dev build, crashing Settings → MCP server) |
| `docs/MCP-UPSTREAM.md` | this file (new) |
| `.github/workflows/mcp-ci.yml` | our CI for `feat/mcp` (new file) |
| `.github/workflows/mcp-upstream-trial.yml` | weekly trial merge of upstream `master` into `feat/mcp`, runner-only, read-only token (new file; cron inert while default branch is the `master` mirror) |
| `.github/dependabot.yml` | Dependabot config, target `feat/mcp` (new file; inert, see above) |
| `.github/workflows/dependabot_auto_merge.yml` | patch/minor auto-merge gate (new file; not proven live) |
| `app/src/main/res/xml/preferences.xml` | one additive Preference entry for the MCP settings screen, after Audit log |
| `app/src/main/res/values/strings.xml` | MCP section + MCP UI/notification strings |
| `app/src/main/AndroidManifest.xml` | `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS` permissions; `.mcp.McpServerService` (exported=false, specialUse). Upstream `NotificationService` stays disabled (#1047) |
| `app/src/main/res/xml/backup_rules.xml` | exclude `mcp.xml` sharedpref from cloud backup + device transfer (holds the pairing token) |
| `app/src/main/res/xml/backup_rules_old.xml` | exclude `mcp.xml` sharedpref from full backup (holds the pairing token) |

All other MCP code is new files under
`app/src/main/java/com/beemdevelopment/aegis/mcp/` (plus one layout and
unit tests under `app/src/test/.../mcp/`). No upstream Java file is
modified, no dependency is added (ServerSocket + org.json + existing
zxing), and the vault format is unchanged.

Keep this table current with every commit that touches an upstream
file.

## CI and Dependabot

- `.github/workflows/mcp-ci.yml` (ours, new) is the CI gate for
  `feat/mcp`: push + PR, Java 21 (temurin, same as upstream), unit
  tests + debug APK, APK uploaded as artifact.
- Upstream's workflows are disabled on this fork through the Actions
  API (a fork setting, no file edits): `build-app-workflow.yaml`
  triggers on every push/PR and runs an emulator instrumented-test
  job, duplicating mcp-ci; `codeql-analysis.yml` only targets
  `master`; `crowdin.yml` is guarded to the upstream repository and
  needs its secret. Re-enable upstream CI only if we ever want the
  instrumented tests as a gate.
- Dependabot limitation, honestly: `.github/dependabot.yml` and
  `.github/workflows/dependabot_auto_merge.yml` (patch/minor
  auto-merge on green CI, majors manual) live on `feat/mcp`, but
  GitHub only reads the Dependabot config from the default branch.
  Our default branch is `master`, the untouchable upstream mirror,
  so Dependabot is **not expected to run and is not proven live**.
  This is acceptable for now because library versions follow
  upstream; revisit only if the default branch ever changes.

## MCP server v1 (Stage B)

- OFF by default. When ON, a foreground service (specialUse) shows a
  persistent notification with port, vault lock state and a Stop action.
  Streamable HTTP JSON-RPC at `POST /mcp` (`initialize`, `ping`,
  `tools/list`, `tools/call`), bind `0.0.0.0`, port configurable
  (default 8933, valid 1024-65535). GET/SSE is refused with 405.
- Bearer pairing token required on every request (401 otherwise),
  compared in constant time and read from config per request, so
  regenerating invalidates the old token immediately. The token is
  never displayed as text: copy, QR (JSON payload with port + token)
  and regenerate only. It is stored in the `mcp` SharedPreferences
  file, which the backup rules above exclude from cloud backup and
  device transfer.
- Tools are exactly `list_accounts`, `search_accounts`, `get_code`.
  No seed/export/QR/add/delete tool exists. Metadata is id (UUID),
  issuer, name, type only.
- Per-account scope `auto` / `approval` / `never`, default `never`
  (including accounts added later), stored in the `mcp` preferences
  keyed by entry UUID. `never` accounts are hidden from list/search
  and refused by `get_code`. Scope picker search hides non-matching
  accounts; select all/none/invert act on visible rows.
- `approval` scope asks via a high-priority notification with
  Approve/Deny actions, 60 s timeout; deny/timeout refuse the code.
  HOTP always needs approval, and after approval the counter is
  incremented and the vault saved (upstream EntryAdapter pattern)
  before the code is returned, so it cannot be replayed; a failed
  save returns no code. Steam/mOTP/Yandex `get_code` is refused with
  `unsupported_type` in v1.
- Locked vault (`!isVaultLoaded()`) refuses every tool with
  `vault_locked`; there is no bypass and auto-lock is not weakened.
  With auto-lock on minimize, background MCP requests will be refused
  until the user unlocks again; the settings screen says so.
- `get_code` is rate limited to once per 5 s per account
  (`rate_limited` with `retry_after_seconds`).
- Separate audit log: JSONL in `filesDir/mcp-audit.jsonl` (not in
  cloud backup), time/tool/account/outcome only, never code, seed or
  token. Viewable in MCP settings and exportable via the existing
  FileProvider (`cache/export/`).
- Vault access from server threads is serialized on one lock in the
  mcp package (upstream vault code is not synchronized), entries are
  snapshotted, and lock state is re-checked before a code is returned.

## Release lanes (batch 2)

- Signing: our own release keystore (kept outside the repo, mode 600,
  plus GitHub secrets `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD`). `app/build.gradle` reads signing only
  from env, so local/CI debug builds without secrets still work; the
  dev/release workflows fail loudly if a secret is missing instead of
  publishing a differently signed APK, and verify the APK certificate
  against the keystore before publishing.
- Version scheme (Sky/VSekat standard): `versionCode` is epoch
  seconds, monotonic across dev and official builds so either
  installs over the other; `versionName` is
  `<upstream>-mcp.dev.N` for dev and `<upstream>-mcp.N` for official,
  keeping the upstream version visible. Upstream values in
  `app/build.gradle` remain the fallback and must be bumped on sync.
- Dev lane (`.github/workflows/mcp-dev.yml`): every `feat/mcp` push
  publishes the rolling `dev` prerelease with stable asset
  `Aegis-dev.apk` + `.sha256` + `update.json` (Obtainium-ready),
  notes carry the changes since the previous dev build.
- Official lane (`.github/workflows/mcp-release.yml`): manual only,
  by pushing tag `v<upstream>-mcp.N` on `feat/mcp` head
  (`workflow_dispatch` is inert while the default branch is the
  `master` mirror, see above), asset `Aegis-<tag>.apk` + `.sha256`
  + `update.json`, changelog since the previous official mcp tag.
  Latest is published only on Xi's word, after device e2e; branch
  pushes and merges never trigger it.
