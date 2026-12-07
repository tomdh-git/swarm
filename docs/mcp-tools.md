# MCP tools

What Claude can do once the server is connected. Secrets are removed from every result.

## Hand out work

| Tool | Does |
|---|---|
| `oc_delegate_task` | start a session with your instructions |
| `oc_task_status` | how that task is doing |

## Watch and steer the workers

| Tool | Does |
|---|---|
| `oc_cpu_status` | a readable table of providers and workers |
| `oc_pipeline` | the same as full JSON |
| `oc_digest` | the summary of finished work |
| `oc_nudge` | send a worker a message, restart or drop it, or leave a hint |

## Sessions

| Tool | Does |
|---|---|
| `oc_list_sessions` | list them |
| `oc_get_session` | one session and its messages, as JSON |
| `oc_get_session_rendered` | the same as readable text |
| `oc_create_session` | create one |
| `oc_switch_model` | change its model |
| `oc_switch_agent` | change its agent |
| `oc_interrupt_session` | stop it |
| `oc_delete_session` | delete it |

## Agents

| Tool | Does |
|---|---|
| `oc_list_agents` | list them |
| `oc_create_agent` | write an agent definition |
| `oc_create_subagent` | start a child session with an agent |

## Kilo keys

| Tool | Does |
|---|---|
| `kilo_status`, `kilo_list_accounts` | the accounts, masked |
| `kilo_switch_account` | use another one |
| `kilo_add_account` | add a key |
| `kilo_rotate` | rest the current one and move on |
| `kilo_clear_cooldown` | make rested ones available again |

These write the active key into OpenCode's `auth.json`.

## OpenCode

| Tool | Does |
|---|---|
| `oc_service_status` | is the background service running, or start it |
