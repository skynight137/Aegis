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
2. Between releases: cherry-pick only security fixes or open upstream
   PRs we need. Mark them in the commit message
   (`upstream-pr: #NNNN`) and drop the cherry-pick once upstream merges
   it.
3. A weekly CI trial merge of `master` into `feat/mcp` surfaces
   conflicts early instead of at release time.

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
| `app/build.gradle` | `applicationId` + FileProvider authority get the `.mcp` suffix |
| `docs/MCP-UPSTREAM.md` | this file (new) |

Keep this table current with every commit that touches an upstream
file.
