// The heart monitor's model: pure, so the pane's surface module can run it frame by frame and a test can too.
// Nothing is prerecorded: each tick draws one new column at the head, shaped by the token rate at that moment.

/** the time one column of trace stands for; a frame draws as many as it spans */
export const TICK_MS = 33
/** columns of trace in one character cell */
export const PER_CELL = 3

// one heartbeat, a column each: P wave, the sharp QRS spike, T wave (1 is full height up)
const BEAT = [0.15, 0.22, 0.12, 0, -0.18, 1, -0.7, -0.12, 0, 0.12, 0.28, 0.32, 0.18, 0]

export type Monitor = {
  /** the height drawn in each column, undefined until the head first passes it */
  trace: (number | undefined)[]
  head: number
  /** how far to the next beat, 0 to 1 */
  phase: number
  /** the column of the beat being drawn, -1 between beats */
  beat: number
  /** the token rate the heart is following, eased toward the measured one */
  rate: number
}

export function createMonitor(columns: number, start = 0.8): Monitor {
  return { trace: new Array<number | undefined>(columns).fill(undefined), head: 0, phase: start, beat: -1, rate: 0 }
}

/** beats a minute for a token rate: a working unit with no tokens yet still beats, slowly */
export function bpmOf(rate: number): number {
  return Math.min(140, 45 + 30 * Math.log2(1 + Math.max(0, rate) / 6))
}

export function tick(m: Monitor, rate: number, isAlive: boolean): void {
  // quick to rise with a burst, slow to fall, so one empty sample is not a skipped heart
  m.rate += (rate - m.rate) * (rate > m.rate ? 0.05 : 0.012)
  if (isAlive) {
    m.phase += (bpmOf(m.rate) / 60) * (TICK_MS / 1000)
    if (m.phase >= 1 && m.beat < 0) {
      m.phase -= 1
      m.beat = 0
    }
  }
  const height = m.beat >= 0 ? BEAT[m.beat]! : 0
  if (m.beat >= 0) m.beat = m.beat + 1 < BEAT.length ? m.beat + 1 : -1
  m.head = (m.head + 1) % m.trace.length
  m.trace[m.head] = height
}

/** one filled rectangle, in cells across and rows down */
export type Mark = { at: string; left: number; top: number; width: number; height: number; color: string }

const MID = 0.56
const UP = 0.5
const DOWN = 0.36
const LINE = 0.09
const round = (n: number) => Math.round(n * 100) / 100

function rowOf(height: number): number {
  return MID - height * (height > 0 ? UP : DOWN)
}

// alpha by how far behind the head a column is, as a share of the width; past the last band it is wiped
const AGE: [number, string][] = [[0.3, 'ff'], [0.45, 'a8'], [0.57, '68'], [0.68, '30']]

/** what is on screen now: only what the head has drawn, fading with age, blank just ahead of it, and the head itself */
export function marks(m: Monitor, color: string): Mark[] {
  const columns = m.trace.length
  const out: Mark[] = []
  let flat: Mark | undefined
  for (let x = 0; x < columns; x++) {
    const height = m.trace[x]
    const alpha = AGE.find(([share]) => (m.head - x + columns) % columns < share * columns)?.[1]
    if (height === undefined || alpha === undefined) {
      flat = undefined
      continue
    }
    const before = m.trace[(x - 1 + columns) % columns]
    const from = rowOf(x === 0 || before === undefined ? height : before)
    const to = rowOf(height)
    const ink = color + alpha
    // a run of level columns is one rectangle
    if (from === to && flat && flat.color === ink && flat.top === round(to)) {
      flat.width = round((x + 1) / PER_CELL - flat.left)
      continue
    }
    const mark = { at: String(x), left: round(x / PER_CELL), top: round(Math.min(from, to)), width: round(1 / PER_CELL), height: round(Math.abs(from - to) + LINE), color: ink }
    out.push(mark)
    flat = from === to ? mark : undefined
  }
  const tip = m.trace[m.head]
  if (tip !== undefined) out.push({ at: 'head', left: round(Math.max(0, (m.head + 0.5) / PER_CELL - 0.25)), top: round(Math.max(0, rowOf(tip) - 0.06)), width: 0.5, height: 0.2, color })

  return out
}

/** how many of each group's units get a row of their own when only `max` rows are drawn: one each in turn, so no group is starved */
export function shareRows(counts: number[], max: number): number[] {
  const shown = counts.map(() => 0)
  let left = max
  for (let turn = 0; left > 0 && counts.some(n => n > turn); turn++) {
    for (let i = 0; i < counts.length && left > 0; i++) {
      if (counts[i]! > turn) {
        shown[i]!++
        left--
      }
    }
  }

  return shown
}

/** `gap` rows between blocks; `isFlat` when each lane has room for one line only */
export type Fit = { shown: number[]; gap: number; isFlat: boolean }

/**
 * The rows each lane may draw so that the pane fits `height` rows: lanes sit `perRow` side by side, each a title, its rows and,
 * when some are left out, a line of dots; `idle` providers without threads take a line each. When that is too tall the gaps go,
 * the idle ones share `idleJoined` lines, and the longest lanes give up rows first.
 */
export function fitRows(counts: number[], perRow: number, height: number, idle: number, idleJoined: number, max: number): Fit {
  const heightOf = (shown: number[], gap: number, below: number) => {
    let total = 0
    let bands = 0
    for (let i = 0; i < counts.length; i += perRow, bands++) {
      total += Math.max(...shown.slice(i, i + perRow).map((n, j) => 1 + n + (counts[i + j]! > n ? 1 : 0)))
    }

    return total + gap * Math.max(0, bands - 1) + (below ? gap + below : 0)
  }
  const full = shareRows(counts, max)
  if (heightOf(full, 1, idle) <= height) return { shown: full, gap: 1, isFlat: false }
  for (let rows = full.reduce((a, b) => a + b, 0); rows >= 0; rows--) {
    const shown = shareRows(counts, rows)
    if (heightOf(shown, 0, idleJoined) <= height) return { shown, gap: 0, isFlat: false }
  }

  return { shown: counts.map(() => 0), gap: 0, isFlat: true }
}

/** a state label without the parts that count up, so it stays the same text while the state does */
export function stateWords(label: string): { words: string; time: string } {
  const time = /(\d+(?:s|m|h))\b/.exec(label)?.[1] ?? ''
  const words = label
    .replace(/\([^)]*\)/g, '')
    .replace(/\b(?:in |for |retry in )?\d+(?:s|m|h)(?: ago)?\b/g, '')
    .replace(/\s+/g, ' ')
    .replace(/[\s,]+$/, '')
    .replace(/ ,/g, ',')
    .trim()

  return { words: words === 'between chunks' ? 'streaming' : words, time }
}
