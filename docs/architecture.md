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

Folders answer two questions: **which layer** (the folder under `swarm/`) and **about what** (the folder under that).

| Layer in `src/main/kotlin/swarm/` | Its job | Files are named |
|---|---|---|
| `app/` | builds every object and passes it to the ones that use it | `...Application` |
| `controller/` | takes a request (HTTP, MCP, a dropped file) and asks the layer below | `...Controller`, `...Tools`, `...View` |
| `manager/` | one entry point per subject; one line per operation | `...Manager` |
| `service/` | the decisions | `...Service`, `...Provider`, `...Limit` |
| `repository/` | what is stored: database tables and files | `...Repository` |
| `client/` | talking to other programs | `...Client` |
| `model/` | the data, with no side effects | the noun itself: `Worker`, `Session` |
| `support/` | settings, logging, running the project's tools | |

A layer uses the ones below it, never the ones above. The subject folders repeat across layers: `worker`, `job`, `review`, `provider`, `session`, `task`.

`app/DaemonApplication.kt` is the map of the whole daemon: read its constructor calls to see who uses whom.

## Libraries

Everything that has nothing to do with agents is in [libraries/](../libraries/README.md): each folder builds its own jar.

## Templates

The shapes you repeat are written once.

A table:

```kotlin
object TaskRepository : TableRepository<TaskRow>(database = SwarmDatabase, table = "tasks", columns = "id,name") {
    override fun read(row: ResultSet) = TaskRow(row.getString(1), row.getString(2))
    fun findRunning() = select("WHERE state='running'")
}
```

An endpoint:

```kotlin
class StatusHttpController(private val status: StatusService) : HttpController {
    override fun Routes.routes() {
        get("/status") { json(status.snapshot()) }
    }
}
```

A tool for Claude:

```kotlin
tool("oc_switch_agent", "Switch the agent of a session.") {
    val session = text("sessionID", "Session ID")
    val agent = text("agent", "Agent name")
    handle {
        SessionCommandService.switchAgent(session(), agent())
        success("sessionID" to session())
    }
}
```

A provider: see [Providers](providers.md).

## The life of a worker

A worker is one OpenCode session on one checklist item. It writes a progress file as it goes, so it can be replaced at any time without starting over.

- **Running** means the session is really generating, checked every 30 seconds.
- **Stalled** means no output and no progress for `STALL_S` seconds. It is interrupted and told to continue.
- **Replaced** with a fresh session when its context grows too large, it stops making progress, keeps failing, or stalls three times.
- **Retired** after too many replacements. The item goes back into the queue.
- **Given up** after `MAX_JOB_MIN` minutes of work (time with the daemon off or the provider paused does not count) or `MAX_EQUIV_FAILS` failed behaviour checks, even while it is busy. The item is parked in `docs/progress/needs_hint.txt` until it gets a newer hint.

## When an item is done

Only the daemon ticks the checklist. A finished worker's item is checked at once, and every finished report is checked again every ten minutes.

| File | Job |
|---|---|
| `repository/checklist/ChecklistRepository.kt` | the only writer of the checklist file |
| `client/gate/GateClient.kt` | runs the target project's check |
| `service/review/ReportJudgementService.kt` | what to do when a worker finishes: tick, send a hint, or record what blocks it |
| `service/review/TickService.kt` | ticks one finished report, and reopens broken items |
| `service/review/ReviewPassService.kt` | goes over every finished report |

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
