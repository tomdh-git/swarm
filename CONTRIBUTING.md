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
| a tool Claude calls | `controller/mcp/tool/`, then add it to `docs/mcp-tools.md` |
| an HTTP endpoint | `controller/http/` |
| a model provider | `providers.json` ([Providers](docs/providers.md)) |
| how rate limits are handled | `service/provider/limit/` |
| a command-line tool | `service/provider/commandline/` |
| stalls, restarts, replacement | `service/worker/` |
| what counts as done | `service/review/` |
| a database table | `repository/` |
| something with nothing to do with agents | `libraries/` |

## Code style

- One main type per file, and the file has its name. The ending says the layer ([Architecture](docs/architecture.md#code)).
- No abbreviations: `retryCount`, not `rtN`.
- Short functions whose names say what they do. A long `if` chain is a `when`.
- A shape that repeats becomes a template.

## Checks

`src/test/kotlin/swarm/` holds plain programs with no test library: add an `expect("what", actual, wanted)` line. When you fix a bug in a decision the program makes, add the case there.

## Restarting a running daemon

Java locks its jars while it runs, so stop the daemon before `installDist`. `installMcp` copies the program to `build/mcp` for the MCP server; close the Claude sessions that use it before rebuilding it.
