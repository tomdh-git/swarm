"""Checks of the repository itself: no state or secrets committed, links and documented tool names real, no mention of removed parts.
Run from anywhere: python scripts/check-repo.py. Looks at the files git tracks or would add."""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
os.chdir(ROOT)
files = subprocess.run(["git", "ls-files", "--cached", "--others", "--exclude-standard"], capture_output=True, text=True, check=True).stdout.split()
files = [f for f in files if os.path.isfile(f)]
problems = []


def text(path):
    with open(path, "rb") as f:
        data = f.read()
    return "" if b"\0" in data else data.decode("utf-8", "replace")


STATE = re.compile(r"(^|/)(accounts\.json|auth\.json|service\.json|state\.json|\.env(\..*)?|.*\.(db|sqlite|log|lock|pid)|keeper-.*\.json)$")
SECRET = re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----|\b(sk-[A-Za-z0-9_-]{24,}|nvapi-[A-Za-z0-9_-]{24,}|AIza[0-9A-Za-z_-]{30,}|gh[pousr]_[A-Za-z0-9]{30,}|eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,})")
REMOVED = re.compile(r"daemon-ts|ocd-kt|parity\.py|\bQWEN_|src/index\.ts|mods/oc-dashboard|ocd-run\.sh")

for f in files:
    if STATE.search(f):
        problems.append(f"{f}: runtime state or secrets file")
    if os.path.getsize(f) > 1_000_000:
        problems.append(f"{f}: larger than 1 MB")
    body = text(f)
    if SECRET.search(body):
        problems.append(f"{f}: looks like it holds a key or token")
    if f != "scripts/check-repo.py" and REMOVED.search(body):
        problems.append(f"{f}: mentions something that was removed ({REMOVED.search(body)[0]})")
    if f.endswith(".sh") and "\r\n" in open(f, "rb").read().decode("utf-8", "replace") and subprocess.run(
            ["git", "check-attr", "eol", f], capture_output=True, text=True).stdout.strip().endswith("lf") is False:
        problems.append(f"{f}: shell script without eol=lf in .gitattributes")
    if f.endswith(".md"):
        for target in re.findall(r"\]\(([^)#\s]+)(?:#[^)]*)?\)", body):
            if "://" not in target and not target.startswith("mailto:") and not os.path.exists(os.path.join(os.path.dirname(f), target)):
                problems.append(f"{f}: broken link to {target}")

declared = set()
for f in files:
    if f.startswith("src/main/kotlin/swarm/controller/mcp/"):
        declared.update(re.findall(r'tool\("((?:oc|kilo)_[a-z_]+)"', text(f)))
documented = set(re.findall(r"`((?:oc|kilo)_[a-z_]+)`", text("docs/mcp-tools.md")))
if not declared:
    problems.append("no tools found in the MCP sources")
for name in sorted(declared - documented):
    problems.append(f"docs/mcp-tools.md: tool {name} is not listed")
for name in sorted(documented - declared):
    problems.append(f"docs/mcp-tools.md: lists a tool the server does not have: {name}")

for p in problems:
    print("PROBLEM", p)
print(f"{len(files)} files checked, {len(problems)} problems")
sys.exit(1 if problems else 0)
