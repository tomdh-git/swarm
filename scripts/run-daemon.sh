#!/bin/bash
# Restarts the daemon whenever it exits. Started by keepalive.py. Build first: ./gradlew installDist
# Exit 0 means another copy holds the port: wait and try again. Five quick crashes in a row slow the retries down.
cd "${BASH_SOURCE%/*}/.." || exit 1
export JAVA_HOME="${JAVA_HOME:-C:/Program Files/Eclipse Adoptium/jdk-17.0.21.10002-hotspot}"
OUT="${OCD_DIR:-$HOME/opencode-mcp-bridge}"
crashes=0
pause() { read -r -t "$1" <> <(:) 2>/dev/null; }
while true; do
  started=$SECONDS
  build/install/swarm/bin/swarm.bat daemon >>"$OUT/keeper-run.out" 2>>"$OUT/ocd.err"
  code=$?
  ran=$((SECONDS - started))
  if [ $code -eq 0 ]; then crashes=0; pause 30; continue; fi
  if [ $ran -gt 120 ]; then crashes=0; else crashes=$((crashes + 1)); fi
  echo "DAEMON EXITED (code $code after ${ran}s), quick crashes $crashes" >>"$OUT/keeper-run.out"
  if [ $crashes -ge 5 ]; then pause 60; else pause 1; fi
done
