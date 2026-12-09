# Providers

A provider is whoever does the work. Everything about them is in `providers.json`, in the state folder.

```json
{
    "opencode": [
        { "id": "zen", "max": 2 },
        {
            "id": "nvidia", "label": "NVIDIA", "provider": "nvidia",
            "model": "nvidia/nemotron-3-ultra-550b-a55b", "max": 1
        }
    ],
    "codex": { "enabled": true, "max": 1 },
    "agy": { "enabled": true, "max": 1 }
}
```

## Adding a model provider

Anything OpenCode can talk to needs no code: add an entry to `opencode` and restart the daemon. It appears in the status and gets its own column in the Workers pane.

| Field | Meaning | Default |
|---|---|---|
| `id` | unique name | required |
| `provider` | OpenCode's provider id | required |
| `model` | model id | required |
| `variant` | model variant | `default` |
| `max` | most workers at once | 0 (off) |
| `label`, `title` | short and long name | the id |
| `limits` | how to react to a rate limit, below | `adaptive` |
| `start` | workers to begin with (`adaptive`) | `max` |
| `stallS` | seconds of silence before a worker is restarted | `STALL_S` |
| `ctxK` | replace a session above this many thousand tokens | `CTX_MAX` |
| `staggerS` | seconds between two requests | 0 |
| `abModel`, `abVariant`, `abPct` | try another model on this percentage of items | off |

`limits` is one of:

- `adaptive`: one worker fewer after a limit, one more every three quiet minutes.
- `rotate-keys`: switch to the next key OpenCode holds for this provider; stop when none is left.
- `kilo-keys`: test the managed Kilo keys with a real request and use one that answers.
- `requesty-keys`: like `kilo-keys` but for Requesty: probes keys against `router.requesty.ai`, tracks a 24-hour rolling budget (200 req/key/day), switches proactively before the daily limit, and adjusts the number of units to what the keys can feed.

`kilo`, `requesty` and `zen` are built in. An entry with the same id changes only the fields it names. `kilo` is the default provider: it is filled first and takes over when another one runs out. `MAXRUN` sets its size. `requesty` starts with max 0; set `"max"` in providers.json to enable it.

## Command-line tools

`codex` (Codex) and `agy` (Antigravity) run as programs, on the account each is signed into.

| Field | Meaning |
|---|---|
| `enabled`, `start`, `max` | whether and how many |
| `signIn` | Antigravity only: `true` while you are ready to sign in. Otherwise no browser page is opened. `POST /provider {"id":"agy","signIn":true}` |
| `effort`, `retryEffort` | reasoning effort, and the one used from the third try |
| `model` | fixed model; empty picks one |
| `timeoutMin` | longest single run |
| `extraArgs` | added to the command line |
| `rotate` | command that switches to another stored account; empty means never |

The number of workers tunes itself: up after successes while the computer has room, halved on a rate limit, zero when the quota is gone. Changes to these entries are picked up without a restart.

Check the terms of a service before pointing `rotate` at several accounts: using them to get past a usage limit is often not allowed.

## Adding a command-line tool

Make a folder in `src/main/kotlin/swarm/service/provider/commandline/` with a class that extends [CommandLineProvider](../src/main/kotlin/swarm/service/provider/commandline/CommandLineProvider.kt), then add it to the list `tools` in [CommandLineWorkerService](../src/main/kotlin/swarm/service/provider/commandline/CommandLineWorkerService.kt). Nothing else needs to change.

```kotlin
object ExampleProvider : CommandLineProvider("example", "Example", "Example (CLI)") {
    override val defaults = jsonOf("enabled" to false, "max" to 1)

    override fun binary(): File? = File("C:/tools/example.exe").takeIf { it.isFile }

    /** the command for one turn, and the text for stdin */
    override fun command(binary: File, worker: CommandLineWorker, settings: CommandLineSettings, message: String) =
        listOf(binary.path, "run", "--json") to message

    /** one line of its JSON output */
    override fun readLine(line: JsonObject, worker: CommandLineWorker, turn: CommandLineTurn) {
        if (line.str("type") == "done") turn.ok = true
    }
}
```

Turns, retries, time limits, rate limits, the number of workers and the status line are all handled for you. [CodexProvider](../src/main/kotlin/swarm/service/provider/commandline/codex/CodexProvider.kt) is a real example.

## Adding a rate-limit behaviour

Write a class that implements [Limit](../src/main/kotlin/swarm/service/provider/limit/Limit.kt) and give it a name in [LimitKind](../src/main/kotlin/swarm/service/provider/limit/LimitKind.kt). Any provider can then ask for it with `"limits"`.
