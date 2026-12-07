# Architecture

```mermaid
graph LR
    Claude[Claude Code] -- MCP --> Mcp[swarm mcp]
    Claude --- Pane[Workers pane]
    Pane -- status --> Daemon[swarm daemon]
    Mcp -- status, messages --> Daemon
    Mcp --> OpenCode[OpenCode service]
    Daemon --> OpenCode
    Daemon --> Tools[Codex, Antigravity]
    OpenCode --> Models[Kilo, Zen, NVIDIA]
```

One program, two commands: `swarm daemon` and `swarm mcp`. They share the OpenCode client and the key store.

## Code

| Folder in `src/main/kotlin/swarm/` | What is in it |
|---|---|
| `daemon/` | startup, the HTTP API on `127.0.0.1:4777`, the SQLite database |
| `workers/` | which item comes next, and the life of each worker |
| `providers/` | who does the work: `opencode/` models and `cli/` tools, keys and limits |
| `review/` | what counts as done: the checklist, the check, the ticking |
| `mcp/` | the tools Claude calls |
| `opencode/` | the client for the OpenCode service |
| `core/` | settings, logging, running processes |

## The life of a worker

A worker is one OpenCode session on one checklist item. It writes a progress file as it goes, so it can be replaced at any time without starting over.

- **Running** means the session is really generating, checked every 30 seconds.
- **Stalled** means no output and no progress for `STALL_S` seconds. It is interrupted and told to continue.
- **Replaced** with a fresh session when its context grows too large, it stops making progress, keeps failing, or stalls three times.
- **Retired** after too many replacements. The item goes back into the queue.

## When an item is done

Only the daemon ticks the checklist. A finished worker's item is checked at once, and every finished report is checked again every ten minutes.

| File in `review/` | Job |
|---|---|
| `Checklist.kt` | the only writer of the checklist file |
| `Gate.kt` | runs the target project's check, and remembers the results |
| `ReportJudge.kt` | what to do when a worker finishes: tick, send a hint, or record what blocks it |
| `ChecklistUpdater.kt` | which finished reports get ticked |

A check that crashes or times out is never counted as a failure.

A ticked item that later turns out not to work is opened again with `POST /reopen` (`{"item": "...", "why": "..."}`): its old report is set aside, the reason becomes the next worker's hint, and it is queued again.

## The target project

The daemon expects these in `OCD_REPO`:

| Path | Purpose |
|---|---|
| `docs/RENDER_CHECKLIST.md` | the items |
| `docs/progress/` | progress files, prompts, hints and review notes |
| `tools/nextitems.py`, `tools/mkeasy.py` | pick the next items and write their prompts |
| `tools/ctx/gate.py` | the check: prints `GATE OK` or `GATE FAIL` |

These names come from the project swarm was built for. Using it elsewhere means providing the same files.

## HTTP API

`GET /status`, `/journal`, `/events`, `/digest`, `/health`, `/tick` and `POST /nudge`, `/kick`, `/rotate`, `/review`, `/provider`, `/tick`, `/checklist`. The server listens on this computer only.
