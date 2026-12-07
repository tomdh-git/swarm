"""Start the built MCP server as Claude Code would and ask it for its tools.  usage: python scripts/smoke-mcp.py"""
import json
import os
import pathlib
import subprocess
import sys

root = pathlib.Path(__file__).resolve().parent.parent
lib = root / "build" / "mcp" / "lib"
if not lib.is_dir():
    sys.exit("build it first: ./gradlew installMcp")

java = os.path.join(os.environ["JAVA_HOME"], "bin", "java") if os.environ.get("JAVA_HOME") else "java"
messages = [
    {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "smoke", "version": "1"}}},
    {"jsonrpc": "2.0", "method": "notifications/initialized"},
    {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
]
run = subprocess.run([java, "-cp", str(lib / "*"), "swarm.MainKt", "mcp"], input="".join(json.dumps(m) + "\n" for m in messages),
                     capture_output=True, text=True, encoding="utf-8", timeout=60)

# stdout must carry the protocol and nothing else, so every line has to parse
replies = {r["id"]: r for r in (json.loads(line) for line in run.stdout.splitlines() if line)}
server = replies[1]["result"]["serverInfo"]["name"]
tools = [t["name"] for t in replies[2]["result"]["tools"]]
if run.returncode != 0 or server != "swarm" or len(tools) != len(set(tools)) or not tools:
    sys.exit("SMOKE FAILED (exit %s)\n%s" % (run.returncode, run.stderr))
print("SMOKE OK: %d tools" % len(tools))
