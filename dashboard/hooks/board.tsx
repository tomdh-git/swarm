// The whole pane's live drawing, in ONE module on one clock: the app shuts modules down when their updates add up to a flood,
// so there is one update per frame however many units there are. Polls only change what it is told; nothing restarts.
import type { ClientModule } from 'claude-code'

import { createMonitor, marks, PER_CELL, tick, TICK_MS, type Monitor } from './pulse'

export type Row = { name: string; theme: string; color: string; rate: number; isAlive: boolean; start: number; words: string; value: string }
/** `more` are the units without a row of their own, counted by colour */
export type Lane = { title: string; head: string; headColor: string; total: number; silent: number; rows: Row[]; more: { theme: string; count: number; drawn: number }[] }
export type BoardProps = {
  lanes: Lane[]
  rest: { title: string; head: string; headColor: string }[]
  isMini: boolean
  /** rows between blocks: none when the pane is short, and then the idle providers share a line */
  gap: number
  /** the pane has room for one line per lane */
  isFlat: boolean
  frameMs: number
  cells: number
  laneWidth: number
  nameColumns: number
  wordColumns: number
  valueColumns: number
}

/** the state on show, how many frames it has been, and the one it is rolling over from */
type Unit = { monitor: Monitor; words: string; theme: string; before: string; beforeTheme: string; age: number }
type State = { units: Map<string, Unit>; latest: BoardProps; frame: number; last: number; lag: number }

// the most columns a late frame may draw to catch up, as a multiple of a normal frame's
const CATCH_UP = 2

// frames arriving this late, as a multiple of their interval, are drawn only every second or third time
const SLOW = 1.4
const VERY_SLOW = 2.5

// a new state rolls in from below over this many frames, and stays at least HOLD before the next one may
const ROLL_FRAMES = 7
const HOLD_FRAMES = 20
// then a long label glides: a rest, then once round
const REST_FRAMES = 26
const CELLS_PER_FRAME = 0.3
const GAP = 4

function unitOf(state: State, row: Row): Unit {
  const columns = state.latest.cells * PER_CELL
  let unit = state.units.get(row.name)
  if (!unit || unit.monitor.trace.length !== columns) {
    unit = { monitor: createMonitor(columns, row.start), words: row.words, theme: row.theme, before: '', beforeTheme: row.theme, age: HOLD_FRAMES }
    state.units.set(row.name, unit)
  }

  return unit
}

const Board: ClientModule<BoardProps, State> = (props, surface) => {
  const { Box, Text } = surface.elements
  let state = surface.state
  if (!state) {
    const first: State = { units: new Map(), latest: props, frame: 0, last: Date.now(), lag: 1 }
    let current = first
    surface.every(props.frameMs, () => {
      current = surface.state ?? current
      // by the clock, so a late frame draws what it missed and the sweep keeps its pace instead of slowing down
      const now = Date.now()
      const usual = Math.round(current.latest.frameMs / TICK_MS)
      const due = Math.max(usual, Math.min(usual * CATCH_UP, Math.round((now - current.last) / TICK_MS)))
      // how late the frames have been running, smoothed: on a busy computer fewer are drawn, and the sweep keeps its pace
      current.lag += ((now - current.last) / current.latest.frameMs - current.lag) * 0.1
      current.last = now
      const shown = new Set<string>()
      for (const lane of current.latest.lanes) {
        for (const row of lane.rows) {
          shown.add(row.name)
          const unit = unitOf(current, row)
          for (let i = 0; i < due; i++) tick(unit.monitor, row.rate, row.isAlive)
          unit.age += due / usual
          // states can flip several times a second: each one on show is left up long enough to read, the latest comes next
          if (row.words !== unit.words && unit.age >= HOLD_FRAMES) {
            unit.before = unit.words
            unit.beforeTheme = unit.theme
            unit.words = row.words
            unit.theme = row.theme
            unit.age = 0
          } else if (row.words === unit.words) {
            unit.theme = row.theme
          }
        }
      }
      for (const name of current.units.keys()) if (!shown.has(name)) current.units.delete(name)
      current.frame++
      const every = current.lag > VERY_SLOW ? 3 : current.lag > SLOW ? 2 : 1
      if (current.frame % every === 0) surface.setState({ ...current })
    })
    surface.setState(first)
    state = first
  }
  state.latest = props
  const live = state

  const trace = (row: Row) => (
    <Box width={props.cells} height={1} flexShrink={0}>
      {marks(unitOf(live, row).monitor, row.color).map(m => (
        <Box key={m.at} position="absolute" left={m.left} top={m.top} width={m.width} height={m.height} backgroundColor={m.color} />
      ))}
    </Box>
  )

  const label = (row: Row) => {
    const unit = unitOf(live, row)
    const room = props.wordColumns
    const rolled = Math.min(1, unit.age / ROLL_FRAMES)
    // eases out, so the new line settles instead of stopping dead
    const lift = Math.round((1 - (1 - rolled) ** 3) * 100) / 100
    const travel = unit.words.length + GAP
    const isLong = unit.words.length > room
    const gliding = Math.max(0, unit.age - ROLL_FRAMES)
    const cycle = REST_FRAMES + Math.ceil(travel / CELLS_PER_FRAME)
    const offset = isLong ? Math.min(travel, Math.max(0, (gliding % cycle) - REST_FRAMES) * CELLS_PER_FRAME) : 0
    const line = (text: string, theme: string, left: number, top: number, width: number) => (
      <Box position="absolute" left={left} top={top} width={width}>
        <Text color={theme} wrap="truncate-end">
          {text}
        </Text>
      </Box>
    )

    return (
      <Box mono width={room} height={1} overflow="hidden" flexShrink={0}>
        {rolled < 1 && line(unit.before, unit.beforeTheme, 0, -lift, room)}
        {line(isLong ? unit.words + ' '.repeat(GAP) + unit.words : unit.words, unit.theme, -Math.round(offset * 100) / 100, Math.round((1 - lift) * 100) / 100, travel + unit.words.length)}
      </Box>
    )
  }

  const others = (lane: Lane) =>
    lane.more.length > 0 && (
      <Text>
        <Text dimColor>+{lane.more.reduce((n, m) => n + m.count, 0)} more </Text>
        {lane.more.map(m => (
          <Text color={m.theme}>
            {'●'.repeat(m.drawn)}
            {m.count > m.drawn ? `×${m.count} ` : ''}
          </Text>
        ))}
      </Text>
    )

  const title = (name: string, head: string, headColor: string) => (
    <Text>
      <Text bold>{name}</Text> <Text color={headColor}>{head}</Text>
    </Text>
  )

  if (props.isMini) {
    return (
      <Box flexDirection="column">
        {props.lanes.map(lane => (
          <Box flexDirection="row" columnGap={1}>
            <Box width={9} flexShrink={0}>
              <Text wrap="truncate-end">{lane.title}</Text>
            </Box>
            {lane.rows.map(trace)}
            {others(lane)}
          </Box>
        ))}
        {props.rest.map(g => title(g.title, g.head, g.headColor))}
      </Box>
    )
  }

  const summary = (lane: Lane) => (
    <Text>
      <Text bold>{lane.title}</Text> <Text color={lane.headColor}>{lane.head}</Text>
      <Text color="success"> · {lane.total} t/s</Text>
      {lane.silent > 0 && <Text color="error"> · {lane.silent} silent</Text>}
    </Text>
  )
  const idle = props.rest.map(g => title(g.title, g.head, g.headColor))
  const below = props.gap ? (
    idle
  ) : (
    <Box flexDirection="row" flexWrap="wrap" columnGap={3}>
      {idle}
    </Box>
  )

  if (props.isFlat) {
    return (
      <Box flexDirection="column">
        {props.lanes.map(lane => (
          <Box flexDirection="row" columnGap={1}>
            {summary(lane)}
            {others(lane)}
          </Box>
        ))}
        {below}
      </Box>
    )
  }

  return (
    <Box flexDirection="column" gap={props.gap}>
      <Box flexDirection="row" flexWrap="wrap" columnGap={2} rowGap={props.gap}>
        {props.lanes.map(lane => (
          <Box flexDirection="column" width={props.laneWidth} flexShrink={0}>
            {summary(lane)}
            {lane.rows.map(row => (
              <Box flexDirection="row" columnGap={1} alignItems="center">
                <Box width={props.nameColumns} flexShrink={0}>
                  <Text wrap="truncate-end">
                    <Text color={row.theme}>● </Text>
                    {row.name}
                  </Text>
                </Box>
                {trace(row)}
                {props.wordColumns > 0 && label(row)}
                {props.valueColumns > 0 && (
                  <Box width={props.valueColumns} flexShrink={0}>
                    <Text wrap="truncate-end" dimColor>
                      {row.value}
                    </Text>
                  </Box>
                )}
              </Box>
            ))}
            {others(lane)}
          </Box>
        ))}
      </Box>
      {below}
    </Box>
  )
}

export default Board
