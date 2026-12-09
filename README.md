# swarm

![The Workers pane: a live heart monitor for every agent, grouped by provider](docs/dashboard.gif)

Run a team of free cloud coding agents from Claude Code.

You give Claude a checklist. swarm keeps several agents working through it, one item each, restarts the ones that stall, switches keys when one runs out, and ticks an item only when its check passes. A pane in the Claude desktop app shows what every agent is doing.

- **Daemon**: keeps the agents running, with or without Claude open.
- **MCP server**: lets Claude hand out tasks, read what an agent did, and steer it.
- **Workers pane**: a live heart monitor for each agent.

Agents come from [OpenCode](https://opencode.ai) providers (Kilo, Zen, NVIDIA, ...) and from command-line tools (Codex, Antigravity).

## Quick start

You need JDK 17, Python 3.12 or newer, and OpenCode 2 (desktop app or command line).

**1. Build**

```powershell
./gradlew installDist installMcp
```

**2. Connect Claude Code**

```powershell
claude mcp add swarm -- java -cp "<path to this folder>/build/mcp/lib/*" swarm.MainKt mcp
```

**3. Start the daemon**

```powershell
Start-Process pythonw scripts/keepalive.py
```

To stop it, create an empty file named `keepalive.stop` in the state folder (`~/opencode-mcp-bridge`). It does not start again by itself after a reboot.

**4. Open the pane** (optional): see [dashboard/](dashboard/README.md).

## Your project

swarm holds no work of its own. It works on another folder, the **target project** (`OCD_REPO`), which provides the checklist, the prompts and the check that decides whether an item is done. See [the target project](docs/architecture.md#the-target-project).

## Documentation

| | |
|---|---|
| [Architecture](docs/architecture.md) | how the pieces fit and what the daemon does |
| [Providers](docs/providers.md) | choosing who does the work, and adding a new one |
| [Configuration](docs/configuration.md) | folders, settings and files |
| [MCP tools](docs/mcp-tools.md) | what Claude can do |
| [Contributing](CONTRIBUTING.md) | building, testing, where to change what |

## Layout

```
src/main/kotlin/swarm/   the program (daemon and MCP server), in layers
libraries/               general-purpose jars the program is built on
src/test/kotlin/swarm/   checks
dashboard/               the Workers pane, a Claude Code mod
scripts/                 keep it running, check the repository
docs/                    documentation
```
