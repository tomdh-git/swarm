# Configuration

Providers are set in `providers.json`: see [Providers](providers.md). Everything else is an environment variable.

## Folders

| Variable | Meaning | Default |
|---|---|---|
| `OCD_REPO` | the target project | `~/Desktop/BlueySenseV2` |
| `OCD_DIR` | state: database, logs, `providers.json`, delegated tasks | `~/opencode-mcp-bridge` |

Nothing the program writes at run time lives in this repository.

## Daemon

| Variable | Meaning | Default |
|---|---|---|
| `OCD_PORT` | HTTP port | 4777 |
| `MAXRUN` | workers on the default provider | 4 |
| `TOPUP` | items prepared ahead | 3 |
| `STALL_S` | seconds of silence before a restart | 240 |
| `MIN_GAP_S` | least seconds between two messages to a worker | 20 |
| `CTX_MAX` | tokens before a session is replaced | 150000 |
| `MAX_ROT` | replacements in six hours before an item is retired | 3 |
| `MAX_JOB_MIN` | minutes one run of an item may take (0 = no limit) | 60 |
| `MAX_EQUIV_FAILS` | failed behaviour checks one run may collect (0 = no limit) | 20 |
| `AUTO_TICK` | `0` to stop ticking finished items at once | on |
| `TICK_EVERY_S` | seconds between full passes (0 = never) | 600 |
| `GATE_PAR` | checks running at once | 2 |
| `GATE_TIMEOUT_S` | seconds before a check is killed | 1200 |
| `SHADOW` | set it to watch without doing anything | off |

To try a new build beside the running daemon:

```powershell
$env:SHADOW = "1"; $env:OCD_PORT = "4778"; build\install\swarm\bin\swarm.bat daemon
```

## MCP server

| Variable | Meaning | Default |
|---|---|---|
| `OCMCP_ALLOWED_DIRECTORIES` | folders sessions may be created in, comma separated | any |
| `OCMCP_AGENTS_DIR` | agent definitions | `~/.opencode/agents` |
| `OCMCP_TASKS_REGISTRY` | list of delegated tasks | `mcp-tasks.json` in the state folder |
| `OPENCODE_CLI_PATH` | the OpenCode program | the desktop app's |
| `OCMCP_KILO_STORE_DIR`, `OCMCP_KILO_ACCOUNTS_PATH`, `OCMCP_KILO_STATE_PATH`, `OCMCP_AUTH_JSON_PATH` | Kilo key store and OpenCode's auth file | OpenCode's own |
