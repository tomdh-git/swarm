import { atom, read, update } from 'claude-code'
import type { EngineInterface, Register } from 'claude-code'

import type { Provider, Snapshot, Thread } from '../types'
import type { BoardProps, Lane } from './board'
import { fitRows, stateWords } from './pulse'

const PANE = 'oc'
const DAEMON = 'http://127.0.0.1:4777'
const REFRESH_MS = 1000
const QUOTA_MS = 30_000
const QUIET_SECONDS = 120
// one column per lane that has threads, side by side
const LANE_MIN = 58
const PANE_COLUMNS = 150
const NAME_COLUMNS = 15
const METER_CELLS = 8
// beside the monitor: the state in words (scrolls when longer), then the rate or how long the state has lasted
const WORD_COLUMNS = 16
const VALUE_COLUMNS = 8
// tokens/s at which the meter is full
const METER_FULL = 60

// Change the tag when the snapshot's fields change: it declines what an earlier
// version stored, which outlives a reload.
const snapshot = atom({ plugin: 'oc-dashboard', key: 'snapshot' } as const, null, {
  shape: 'snapshot-5',
})

const quota = atom({ plugin: 'oc-dashboard', key: 'quota' } as const, null, {
  shape: 'quota-1',
})

// fixed colors, six digits: the monitor adds its own fading to them
const LINE = { success: '#2fbf71', warning: '#e0a526', error: '#ef5350', inactive: '#8a8a8a' } as Record<string, string>
// phases in which the heart beats; waiting, silent and idle flatline
const WORKING = new Set(['stream', 'think', 'tool'])
const MINI_CELLS = 7
// The app drops a drawing past 100,000 characters, and one is sent every frame, so its cost must not grow with the units:
// at most ROWS_MAX of them get a monitor (fewer when the pane is short), sharing MONITOR_BUDGET cells of trace, and the rest are one dot each.
const ROWS_MAX = 26
const MONITOR_MAX = 24
const MONITOR_BUDGET = 200
// dots drawn per colour before they are only counted
const DOTS_MAX = 60
// a frame this often; each time the app complains of a flood, half as often
const FRAME_MS = 66
let floods = 0
// after the app drops a drawing, how long the plain meter stands in before another is tried
const RETRY_MS = 15_000
let faults: string[] = []
let brokenUntil = 0
let generation = 0

/** where in its first beat a unit starts, so they do not all beat together */
function startOf(name: string): number {
  return ([...name].reduce((sum, c) => (sum * 31 + c.charCodeAt(0)) % 997, 7) % 100) / 100
}

function parse(text: string): Snapshot {
  const raw = JSON.parse(text)
  const threads: Thread[] = (raw.units ?? []).map((u: any) => ({
    name: String(u.name).replace(/^U-E/, ''),
    provider: u.provider ?? 'kilo',
    isRunning: Boolean(u.running),
    quietSeconds: Number(u.stalledS ?? u.actIdleS ?? u.idleS ?? 0),
    doing: u.doing ?? 'working',
    // a tool script it ran (gate.py) is not a file it is working on
    file: String(u.file ?? '').endsWith('.py') ? '' : String(u.file ?? ''),
    tokS: Number(u.tokS ?? 0),
    tokK: Number(u.tokK ?? 0),
    lastDeltaS: Number(u.lastDeltaS ?? -1),
    phase: String(u.phase ?? 'unknown'),
    phaseLabel: String(u.phaseLabel ?? ''),
  }))
  // by name, so a cell keeps its place between refreshes
  threads.sort((a, b) => a.provider.localeCompare(b.provider) || a.name.localeCompare(b.name))

  return { providers: raw.providers ?? [], threads }
}

async function refresh($: EngineInterface) {
  let next: Snapshot
  try {
    const res = await $.http.fetch(`${DAEMON}/status`)
    next = res.ok ? parse(res.text) : offline(`the daemon answered ${res.status}`)
  } catch {
    next = offline('the daemon is not running')
  }
  await update($, snapshot, () => next)
}

/** the share of the tightest bucket that is used, or nothing when the report is not a quota report */
function parseQuota(text: string): number | undefined {
  const report = JSON.parse(text)
  if (report.command?.name !== 'usage') return undefined
  const left: number[] = (report.command.data?.groups ?? [])
    .flatMap((g: any) => g.buckets ?? [])
    .map((b: any) => b.remaining_fraction)
    .filter((f: unknown) => typeof f === 'number')

  return left.length === 0 ? undefined : (1 - Math.min(...left)) * 100
}

// `/usage` is answered by agy itself, with no model request, so reading it costs no quota
async function refreshQuota($: EngineInterface) {
  let usedPct: number | undefined
  try {
    const base = await $.env.get('LOCALAPPDATA')
    // one log file, overwritten each time: by default every call would leave a new one
    const log = ['--log-file', `${base}\\Temp\\agy-usage.log`]
    const argv = [`${base}\\agy\\bin\\agy.exe`, ...log, '-p', '/usage', '--output-format', 'json']
    // shorter than the interval, so a hung call never overlaps the next
    const res = await $.process.run(argv, { timeoutMs: 25_000 })
    usedPct = parseQuota(res.stdout)
  } catch {
    usedPct = undefined
  }
  await update($, quota, () => (usedPct === undefined ? null : { usedPct }))
}

function offline(error: string): Snapshot {
  return { error, providers: [], threads: [] }
}

function clock(ms: number): string {
  const d = new Date(ms)
  const two = (n: number) => String(n).padStart(2, '0')

  return `${d.getMonth() + 1}/${d.getDate()} ${two(d.getHours())}:${two(d.getMinutes())}`
}

function age(seconds: number): string {
  return seconds < 5400 ? `${Math.round(seconds / 60)}m` : `${Math.round(seconds / 3600)}h`
}

const PHASE_COLOR: Record<string, string | undefined> = {
  stream: 'success',
  think: 'success',
  tool: 'success',
  wait: 'warning',
  retry: 'warning',
  silent: 'error',
  unknown: 'inactive',
  idle: 'inactive',
  backoff: 'inactive',
  paused: 'inactive',
}

/** a bar that fills with the tokens/s streaming in right now, and the unit's real phase: only "silent" means connected and quiet with nothing explaining it */
function meter(Text: any, t: Thread) {
  const on = t.phase === 'stream' ? Math.min(METER_CELLS, Math.max(1, Math.ceil((t.tokS / METER_FULL) * METER_CELLS))) : 0
  const label = t.phase === 'stream' && t.tokS > 0 ? `${t.tokS} t/s` : t.phaseLabel

  return (
    <Text>
      <Text color="success">{'█'.repeat(on)}</Text>
      <Text dimColor>{'░'.repeat(METER_CELLS - on)}</Text>
      <Text color={PHASE_COLOR[t.phase]}> {label}</Text>
    </Text>
  )
}

function colorOf(t: Thread): string {
  return PHASE_COLOR[t.phase] ?? 'inactive'
}

/** the units that get a row, silent ones first since they need a look, kept in name order; and the others */
function rowsOf(threads: Thread[], count: number): { drawn: Thread[]; rest: Thread[] } {
  const picked = new Set([...threads].sort((a, b) => Number(b.phase === 'silent') - Number(a.phase === 'silent')).slice(0, count))

  return { drawn: threads.filter(t => picked.has(t)), rest: threads.filter(t => !picked.has(t)) }
}

/** the units without a row, as a count of each colour; no more than `room` dots, so their line does not wrap */
function dots(threads: Thread[], room: number): Lane['more'] {
  const by = new Map<string, number>()
  for (const t of threads) by.set(colorOf(t), (by.get(colorOf(t)) ?? 0) + 1)
  const most = Math.max(1, Math.min(DOTS_MAX, Math.floor(room / Math.max(1, by.size))))

  return [...by].map(([theme, count]) => ({ theme, count, drawn: Math.min(most, count) }))
}

/** The daemon looks at an out provider again long before its quota resets: that look is not when it comes back. */
function outFor({ resetAt, retryAt }: Provider): string {
  if (resetAt && resetAt > Date.now() && (!retryAt || resetAt >= retryAt - 60_000)) return ` until ${clock(resetAt)}`

  return retryAt ? `, next check ${clock(retryAt)}` : ''
}

/** the few words beside a provider's name, for when its threads do not say it all */
function headline(provider: Provider | undefined, count: number): { text: string; color: string } {
  // threads of a provider the daemon does not manage have no provider row
  if (!provider) return { text: `${count}`, color: 'inactive' }
  if (provider.state === 'out') return { text: `out${outFor(provider)}`, color: 'error' }
  if (provider.state === 'missing') return { text: 'not installed', color: 'inactive' }
  if (provider.state === 'off') return { text: 'off', color: 'inactive' }
  const usage = provider.usedPct === undefined ? '' : ` · ${Math.round(provider.usedPct)}% used`

  return { text: count === 0 ? `idle${usage}` : `${count}${usage}`, color: 'inactive' }
}

export const register: Register = on => {
  on('session.start', async ($, e, next) => {
    await $.command.register({
      name: 'oc',
      description: 'Show what each worker thread is doing',
    })
    void $.ui.open({ id: PANE, title: 'Workers', columns: PANE_COLUMNS })
    void refresh($)
    $.clock.every(REFRESH_MS, () => void refresh($))
    void refreshQuota($)
    $.clock.every(QUOTA_MS, () => void refreshQuota($))

    return next(e)
  })

  // the app dropped one of the live drawings: keep its reason where it can be read, show the meter, and try again shortly
  on('ui.fault', async ($, e, next) => {
    faults = [...faults.slice(-40), `${new Date().toISOString()} ${e.module} ${e.element} ${e.phase}: ${e.reason}`]
    if (Date.now() >= brokenUntil) {
      brokenUntil = Date.now() + RETRY_MS
      generation++
      if (e.reason.includes('flood')) floods = Math.min(2, floods + 1)
    }
    const home = await $.env.get('USERPROFILE')
    await $.fs.write(`${home}/opencode-mcp-bridge/oc-dashboard-fault.log`, faults.join('\n') + '\n')

    return next(e)
  })

  on('command.run', { command: 'oc' }, async $ => {
    await $.ui.open({ id: PANE, title: 'Workers', columns: PANE_COLUMNS })
    await refresh($)
    await refreshQuota($)

    return { text: 'Worker status opened.' }
  })

  on('ui.render', { component: 'Pane', requestId: PANE }, async ($, e) => {
    const { Box, Text } = $.ui.resolve(e)
    // only the desktop app draws part of a character, which the live monitor needs; elsewhere the block meter stands in
    const { Client } = $.ui.resolve(e) as any
    const isLive = e.surface === 'desktop' && Date.now() >= brokenUntil
    const view = await read($, snapshot)
    if (!view) return <Text dimColor>Reading the daemon…</Text>
    if (view.error) return <Text color="error">Not connected: {view.error}.</Text>

    const agy = await read($, quota)
    // the daemon's own figure wins; it reports none for Antigravity yet
    const providers = view.providers.map(p =>
      p.id === 'agy' && p.usedPct === undefined && agy ? { ...p, usedPct: agy.usedPct } : p,
    )

    // one group per provider the daemon reports, in its order; a thread of any other provider (a model trial, a delegated
    // task) gets a group of its own: no running thread is ever hidden
    const known = new Set(providers.map(p => p.id))
    const others = [...new Set(view.threads.map(t => t.provider).filter(id => !known.has(id)))]
    const columns = [...providers.map(p => ({ id: p.id, title: p.label ?? p.id })), ...others.map(id => ({ id, title: id }))]

    const groups = columns.map(group => {
      const provider = providers.find(p => p.id === group.id)
      const threads = view.threads.filter(t => t.provider === group.id)

      return { ...group, threads, head: headline(provider, threads.length) }
    })

    const isMini = e.props.placement === 'widget'
    const busy = groups.filter(g => g.threads.length > 0)
    // as many lanes side by side as fit, each as wide as the room allows; the rest wrap onto the next row
    const room = Number(e.props.bodyColumns ?? PANE_COLUMNS)
    const perRow = Math.max(1, Math.min(busy.length || 1, Math.floor((room + 2) / (LANE_MIN + 2))))
    const laneWidth = Math.floor((room - 2 * (perRow - 1)) / perRow)
    const rest = groups.filter(g => g.threads.length === 0)
    // what is left for the monitor decides what else fits: the words go first when the pane is narrow, then the number
    const valueColumns = laneWidth >= 34 ? VALUE_COLUMNS : 0
    const wordColumns = laneWidth >= 52 ? WORD_COLUMNS : 0
    const taken = NAME_COLUMNS + 1 + (valueColumns ? valueColumns + 1 : 0) + (wordColumns ? wordColumns + 1 : 0)
    // as many rows as the pane's height takes, the longest lanes collapsing first
    const height = Number(e.props.scroll?.bodyRows ?? 40)
    const joined = rest.length === 0 ? 0 : Math.ceil(rest.reduce((n, g) => n + g.title.length + g.head.text.length + 3, 0) / room)
    const fit = fitRows(busy.map(g => g.threads.length), perRow, height, rest.length, joined, ROWS_MAX)
    const { shown } = fit
    const widest = Math.min(MONITOR_MAX, Math.floor(MONITOR_BUDGET / Math.max(1, shown.reduce((a, b) => a + b, 0))))
    const cells = isMini ? MINI_CELLS : Math.max(6, Math.min(widest, laneWidth - taken))

    if (isLive) {
      const lanes: Lane[] = busy.map((g, i) => ({
        title: g.title,
        head: g.head.text,
        headColor: g.head.color,
        total: g.threads.reduce((n, t) => n + t.tokS, 0),
        silent: g.threads.filter(t => t.phase === 'silent').length,
        more: dots(rowsOf(g.threads, shown[i]!).rest, (fit.isFlat ? room : laneWidth) - (fit.isFlat ? 40 : 12)),
        rows: rowsOf(g.threads, shown[i]!).drawn.map(t => {
          const state = stateWords(t.phaseLabel)
          const isAlive = WORKING.has(t.phase)

          return {
            name: t.name,
            theme: colorOf(t),
            color: LINE[colorOf(t)] ?? LINE.inactive!,
            rate: isAlive ? t.tokS : 0,
            isAlive,
            start: startOf(t.name),
            words: state.words,
            value: t.phase === 'stream' && t.tokS > 0 ? `${t.tokS} t/s` : state.time,
          }
        }),
      }))
      const board: BoardProps = {
        lanes,
        rest: rest.map(g => ({ title: g.title, head: g.head.text, headColor: g.head.color })),
        isMini,
        gap: fit.gap,
        isFlat: fit.isFlat,
        frameMs: FRAME_MS * 2 ** floods,
        cells,
        laneWidth,
        nameColumns: NAME_COLUMNS,
        wordColumns,
        valueColumns,
      }

      // a new key after a fault: the app keeps a dropped module dropped
      return <Client key={generation ? `board-${generation}` : 'board'} module="./board.tsx" width="100%" props={board} />
    }

    // everywhere else, and while a dropped drawing waits for its retry, plain text
    const idle = rest.map(g => (
      <Text>
        <Text bold>{g.title}</Text> <Text color={g.head.color}>{g.head.text}</Text>
      </Text>
    ))

    return (
      <Box flexDirection="column" gap={fit.gap}>
        <Box flexDirection="row" flexWrap="wrap" columnGap={2} rowGap={fit.gap}>
          {busy.map((g, i) => (
            <Box key={g.title} flexDirection="column" width={fit.isFlat ? room : laneWidth} flexShrink={0}>
              <Text>
                <Text bold>{g.title}</Text> <Text color={g.head.color}>{g.head.text}</Text>
                <Text color="success"> · {g.threads.reduce((n, t) => n + t.tokS, 0)} t/s</Text>
                {g.threads.some(t => t.phase === 'silent') && <Text color="error"> · {g.threads.filter(t => t.phase === 'silent').length} silent</Text>}
              </Text>
              {rowsOf(g.threads, shown[i]!).drawn.map(t => (
                <Box key={t.name} flexDirection="row" columnGap={1}>
                  <Box width={NAME_COLUMNS} flexShrink={0}>
                    <Text wrap="truncate-end">
                      <Text color={colorOf(t)}>● </Text>
                      {t.name}
                    </Text>
                  </Box>
                  <Box flexGrow={1} flexShrink={1}>
                    <Text wrap="truncate-end">{meter(Text, t)}</Text>
                  </Box>
                </Box>
              ))}
              {g.threads.length > shown[i]! && <Text dimColor>+{g.threads.length - shown[i]!} more</Text>}
            </Box>
          ))}
        </Box>
        {fit.gap ? idle : rest.length > 0 && <Box flexDirection="row" flexWrap="wrap" columnGap={3}>{idle}</Box>}
      </Box>
    )
  })
}
