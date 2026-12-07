# Contributing

## Build and check

You need JDK 17 (`JAVA_HOME`) and Python 3.12 or newer.

```powershell
./gradlew check installDist installMcp
```

```powershell
python scripts/smoke-mcp.py
```

```powershell
python scripts/check-repo.py
```

For the Workers pane, from `dashboard/`:

```powershell
claude plugin test .
```

GitHub Actions runs all of these on Windows and Linux.

## Where to change what

| To change | Look in |
|---|---|
| a tool Claude calls | `mcp/*Tools.kt`, then add it to `docs/mcp-tools.md` |
| a model provider | `providers.json` ([Providers](docs/providers.md)) |
| how rate limits are handled | `providers/opencode/` |
| a command-line tool | `providers/cli/` |
| stalls, restarts, replacement | `workers/WorkerRunner.kt` |
| what counts as done | `review/` |

## Checks

`src/test/kotlin/swarm/` holds plain programs with no test library: add an `expect("what", actual, wanted)` line. When you fix a bug in a decision the program makes, add the case there.

## Restarting a running daemon

Java locks its jars while it runs, so stop the daemon before `installDist`. `installMcp` copies the program to `build/mcp` for the MCP server; close the Claude sessions that use it before rebuilding it.
