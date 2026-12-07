"""Keeps the OpenCode service and the swarm daemon running without the Claude app.

Run detached with pythonw. Stop: create the file keepalive.stop in the state folder (OCD_DIR, default ~/opencode-mcp-bridge).
Log: keepalive.log there. Does not survive a reboot.
To run something whenever the checklist counts change, put the command as a JSON list in on-checklist-change.json there.
"""
import json, os, socket, subprocess, time, urllib.request

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HOME = os.environ.get("USERPROFILE") or os.path.expanduser("~")
STATE = os.environ.get("OCD_DIR") or os.path.join(HOME, "opencode-mcp-bridge")
LOG = os.path.join(STATE, "keepalive.log")
STOP = os.path.join(STATE, "keepalive.stop")
CLI = HOME + r"\AppData\Roaming\ai.opencode.desktop\cli\2.3.0-x64\opencode-cli.exe"
BASH = r"C:\Program Files\Git\bin\bash.exe"
SERVICE_PORT = 28894
API = "http://127.0.0.1:4777"
NOWIN = 0x08000000 | 0x00000200          # CREATE_NO_WINDOW | CREATE_NEW_PROCESS_GROUP
# which providers run, and how many threads each, is in providers.json in the state folder
ENV = dict(os.environ, TOPUP="5", STALL_S="240", AGY_CLI_DISABLE_AUTO_UPDATE="true",
           JAVA_HOME=r"C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot")
ENV["LOCALAPPDATA"] = HOME + r"\AppData\Local"      # missing in a WMI-launched process: the daemon looks for agy.exe under it
ENV["AGY_BIN"] = HOME + r"\AppData\Local\Packages\Claude_pzs8sxrjxfjjc\LocalCache\Local\agy\bin\agy.exe"   # agy was installed from inside the Claude app
# a WMI-launched process gets a shorter PATH than a login shell: the daemon needs these to find the external CLIs
ENV["PATH"] = os.pathsep.join([HOME + r"\AppData\Local\agy\bin", HOME + r"\AppData\Roaming\npm", HOME + r"\.bun\bin",
                               os.environ.get("PATH", "")])


def say(msg):
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(time.strftime("%m-%d %H:%M:%S ") + msg + "\n")


def procs(pattern, names="bash|cmd|java"):
    """pids of processes whose command line matches the regex (never this query itself)"""
    q = ("Get-CimInstance Win32_Process | Where-Object {{ $_.ProcessId -ne $PID -and $_.Name -match '^({0})\\.exe$' "
         "-and $_.CommandLine -match '{1}' }} | ForEach-Object ProcessId").format(names, pattern)
    r = subprocess.run(["powershell", "-NoProfile", "-Command", q], capture_output=True, text=True, creationflags=0x08000000, timeout=60)
    if r.returncode != 0:
        raise RuntimeError("process query failed")
    return [int(x) for x in r.stdout.split()]


def kill(pids):
    for p in pids:
        subprocess.run(["taskkill", "/PID", str(p), "/F"], capture_output=True, creationflags=0x08000000)


def port_open():
    try:
        socket.create_connection(("127.0.0.1", SERVICE_PORT), timeout=5).close()
        return True
    except OSError:
        return False


def status():
    try:
        return json.load(urllib.request.urlopen(API + "/status", timeout=15))
    except Exception:
        return None


def kick():
    try:
        urllib.request.urlopen(urllib.request.Request(API + "/kick", data=b"", method="POST"), timeout=15).read()
    except Exception:
        pass


def start_service():
    subprocess.Popen([CLI, "serve", "--service"], env=ENV, creationflags=NOWIN,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    say("started the unit service")


def dash_up():
    try:
        socket.create_connection(("127.0.0.1", 4790), timeout=3).close()
        return True
    except OSError:
        return False


def start_dash():
    subprocess.Popen(["pythonw", HOME + r"\Desktop\BlueySenseV2\tools\dash_server.py"], creationflags=NOWIN,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    say("started the dashboard")


def on_checklist_change():
    """Runs the command in on-checklist-change.json (state folder), a JSON list of arguments, if that file exists."""
    path = os.path.join(STATE, "on-checklist-change.json")
    if not os.path.exists(path):
        return
    with open(path, encoding="utf-8") as f:
        r = subprocess.run(json.load(f), capture_output=True, text=True, creationflags=0x08000000, timeout=60)
    if r.returncode != 0:
        say("on-checklist-change failed: %s" % r.stderr.strip()[-200:])


def stop_daemon():
    kill(procs(r"run-daemon\.sh|build.install.swarm"))


def start_daemon():
    subprocess.Popen([BASH, "scripts/run-daemon.sh"], cwd=REPO, env=ENV, creationflags=NOWIN,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    say("started the daemon")


def main():
    lock = socket.socket()
    try:
        lock.bind(("127.0.0.1", 47791))      # single instance
    except OSError:
        return
    say("keepalive up, pid %d" % os.getpid())
    now = time.time()
    port_bad = api_bad = no_units = 0
    counts = None
    done, done_at, zen_out_at, last_service_restart, last_report = None, now, None, now, 0
    while not os.path.exists(STOP):
        try:
            now = time.time()
            if not dash_up():
                start_dash()
            svc = procs(r"serve --service", "opencode-cli")
            port_bad = 0 if port_open() else port_bad + 1
            if not svc:
                start_service(); port_bad = 0; time.sleep(20)
            elif port_bad >= 5:
                kill(svc); say("service not answering, killed"); port_bad = 0; time.sleep(5); start_service(); time.sleep(20)
            if not procs(r"run-daemon\.sh", "bash"):
                stop_daemon(); start_daemon(); api_bad = 0; time.sleep(30)
            s = status()
            api_bad = 0 if s else api_bad + 1
            if api_bad >= 5:
                say("daemon not answering for 5 checks, restarting"); stop_daemon(); time.sleep(5); start_daemon(); api_bad = 0
            if s:
                units = s.get("units") or []
                no_units = 0 if units else no_units + 1
                if no_units >= 3:
                    kick(); say("no units, kicked"); no_units = 0
                d = s["checklist"]["done"]
                if d != done:
                    done, done_at = d, now
                if (d, s["checklist"]["open"]) != counts:
                    counts = (d, s["checklist"]["open"])
                    on_checklist_change()
                zen = next((p for p in s.get("providers", []) if p["id"] == "zen"), {})
                zen_out_at = (zen_out_at or now) if zen.get("state") == "out" else None
                # nothing ticked for 90 min: restart the unit service (at most every 3 h)
                if s["checklist"]["open"] > 0 and now - done_at > 5400 and now - last_service_restart > 10800:
                    say("no tick for 90 min, restarting the unit service"); kill(procs(r"serve --service", "opencode-cli")); time.sleep(5); start_service()
                    last_service_restart, done_at = now, now; time.sleep(20); kick()
                # Zen keys are only re-checked on a daemon start: retry every 6 h
                elif zen_out_at and now - zen_out_at > 21600:
                    say("Zen out for 6 h, restarting the daemon to recheck keys"); stop_daemon(); time.sleep(5); start_daemon(); zen_out_at = None
                if now - last_report > 1800:
                    last_report = now
                    say("done %d open %d units %d %s" % (d, s["checklist"]["open"], len(units),
                        " ".join("%s:%s/%s" % (p["id"], p["state"], p.get("running")) for p in s.get("providers", []))))
        except Exception as e:
            say("error: %s" % str(e)[:200])
        time.sleep(60)
    say("stop file seen, exiting (service and daemon left running)")


if __name__ == "__main__":
    main()
