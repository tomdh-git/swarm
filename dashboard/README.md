# Workers pane

A Claude Code mod (`oc-dashboard`): a pane beside the chat with a live heart monitor for every unit of the daemon, grouped by provider. The more tokens a unit streams, the faster its heart beats; waiting and silent units flatline. Beside each line is the unit's state (it rolls over when it changes) and its token rate. Display only. `/oc` opens it.

It reads `http://127.0.0.1:4777/status`. To load it in any session: `claude --plugin-dir <this folder>`, or add the folder to `CLAUDE_CODE_PLUGIN_DIRS`.

## How it draws

- `hooks/register.tsx` polls the daemon and lays out the pane; there is one layout and no stand-in for it: other surfaces only say that the monitor draws in the desktop app.
- `hooks/board.tsx` draws the desktop pane in ONE module on one clock. One module per unit was shut down by the app for sending too many updates.
- However many units run, at most 20 get a monitor (silent ones first); the others are one colored dot each, so the drawing stays the same size.
- On a busy computer, late frames are drawn less often while the sweep keeps its pace.
- `hooks/pulse.ts` is the monitor's model, with no drawing in it.
- If the app drops the drawing, its reason is written to `~/opencode-mcp-bridge/oc-dashboard-fault.log` and it retries.

Test: `claude plugin test .` (needs a Claude Code new enough to draw fractions of a character cell).
