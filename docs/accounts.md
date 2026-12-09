# Where account switching lives

| Provider | Decides when to switch | Does the switch | Talks to the outside |
|---|---|---|---|
| Kilo | `KiloKeyPool` (with `KiloBudget`, `UnitTarget`, `KiloKeyHealthService`) | `KiloAccountService` | `KiloGatewayClient`, `OpenCodeCredentialClient` |
| `"limits": "rotate-keys"` | `AccountRotationLimit` | `CredentialRotationService` | `OpenCodeCredentialClient` |
| Requesty | `RequestyKeyPool` | `RequestyKeyPool` | `RequestyKeyPool` |
| Codex | the command-line provider | `CodexAccountService` | `CodexMultiAuthClient` |
| Antigravity | the command-line provider | `AntigravityAccountService` | `AntigravityClient` |

Services are under `service/provider/`, clients under `client/`.

## Files the Kilo code reads and writes

| File | Class | Shared with |
|---|---|---|
| `accounts.json`, `state.json` | `KiloAccountRepository` | the MCP tools |
| `auth.json` | `OpenCodeAuthFileRepository` | the opencode command line |
| `kilo-usage.json` | `KiloUsageRepository` | the daemon after a restart |
| `watchdog-keys.json` | `KiloAuditRepository` | the python tools |

A file named `norotate` in the state directory stops the Kilo pool from switching.

Check the terms of a service before storing several accounts for it: using them to get past a usage limit is often not allowed.
