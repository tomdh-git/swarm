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

`kilo` and `zen` are built in. An entry with the same id changes only the fields it names. `kilo` is the default provider: it is filled first and takes over when another one runs out. `MAXRUN` sets its size.

## Command-line tools

`codex` (Codex) and `agy` (Antigravity) run as programs, on the account each is signed into.

| Field | Meaning |
|---|---|
| `enabled`, `start`, `max` | whether and how many |
| `effort`, `retryEffort` | reasoning effort, and the one used from the third try |
| `model` | fixed model; empty picks one |
| `timeoutMin` | longest single run |
| `extraArgs` | added to the command line |
| `rotate` | command that switches to another stored account; empty means never |

The number of workers tunes itself: up after successes while the computer has room, halved on a rate limit, zero when the quota is gone. Changes to these entries are picked up without a restart.

Check the terms of a service before pointing `rotate` at several accounts: using them to get past a usage limit is often not allowed.

## Adding a command-line tool

1. Write a class in `src/main/kotlin/swarm/providers/cli/` that extends `CliProvider`. It says where the program is, how to start one turn, and how to read its output. [Codex.kt](../src/main/kotlin/swarm/providers/cli/Codex.kt) is the shorter example.
2. Add it to the list `clis` in [CliWorkers.kt](../src/main/kotlin/swarm/providers/cli/CliWorkers.kt).

Nothing else needs to change.
