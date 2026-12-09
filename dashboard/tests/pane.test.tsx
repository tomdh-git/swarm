import { expect, test } from 'claude-code/testing'

import { bpmOf, createMonitor, fitRows, marks, PER_CELL, shareRows, stateWords, tick, TICK_MS } from '../hooks/pulse'

const PANE = {
  plugin: 'oc-dashboard',
  component: 'Pane',
  requestId: 'oc',
  props: {
    title: 'Workers',
    isFocused: false,
    bodyColumns: 55,
    placement: 'dock',
    scroll: { offset: 0, bodyRows: 40 },
    view: {},
  },
} as const

const STATUS = JSON.stringify({
  providers: [
    { id: 'kilo', label: 'Kilo', state: 'ok' },
    { id: 'zen', label: 'Zen', state: 'ok' },
    { id: 'codex', label: 'ChatGPT', state: 'ok', usedPct: 1 },
    { id: 'agy', label: 'Antigravity', state: 'missing' },
  ],
  units: [
    { name: 'U-EX4.1', provider: 'kilo', running: true, phase: 'stream', phaseLabel: 'streaming', tokS: 64 },
    { name: 'U-EX5.2', provider: 'codex', running: true, phase: 'silent', phaseLabel: 'silent 15m', tokS: 0 },
  ],
})

const OPEN = {
  command: 'oc',
  args: '',
  origin: { kind: 'composer' },
  presentation: { isFullscreen: true, columns: 120 },
} as const

test('on desktop each unit has a monitor that beats only while the unit works, with its rate beside it', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: STATUS } }))

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop' })
  for (const text of [/ChatGPT/, /X4\.1/, /64 t\/s/, /15m/, /not installed/]) {
    expect(await ui.find({ type: 'Text', text, in: 'board' } as any)).toBeDefined()
  }
  // one module draws everything; the working unit's monitor grows beats (tall marks), in its own color, the silent one stays flat
  await ui.advance(66 * 45)
  const marked = (await ui.findAll({ type: 'Box', in: 'board' } as any)).filter(b => b.props.backgroundColor)
  const tall = (color: string) => marked.filter(b => String(b.props.backgroundColor).startsWith(color) && Number(b.props.height) > 0.3).length
  expect(tall('#2fbf71')).toBeGreaterThan(0)
  expect(tall('#ef5350')).toBe(0)
  expect(marked.some(b => String(b.props.backgroundColor).startsWith('#ef5350'))).toBe(true)
  // the whole drawing stays inside what the app accepts
  const everything = await ui.findAll({ type: 'Box', in: 'board' } as any)
  expect(JSON.stringify(everything.map(b => b.props)).length).toBeLessThan(40_000)
  await ui.unmount()
})

test('there is no second layout: other surfaces only say where the monitor draws', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: STATUS } }))

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'terminal' })
  expect(await ui.find({ type: 'Text', text: /draws in the desktop app/ })).toBeDefined()
  await ui.unmount()
})

test('more tokens make a faster heart, drawn only as far as the head has got, and one empty sample hardly slows it', async () => {
  expect(bpmOf(60)).toBeGreaterThan(bpmOf(8))
  const beats = (rate: number) => {
    const m = createMonitor(2000, 0)
    let count = 0
    for (let i = 0; i < 1500; i++) {
      tick(m, rate, true)
      if (m.trace[m.head] === 1) count++
    }

    return { m, count }
  }
  expect(beats(80).count).toBeGreaterThan(beats(2).count * 2)
  const { m } = beats(60)
  const before = m.rate
  tick(m, 0, true)
  expect(m.rate).toBeGreaterThan(before * 0.97)

  const young = createMonitor(100, 0)
  for (let i = 0; i < 20; i++) tick(young, 20, true)
  // 20 columns drawn of 100: nothing to the right of the head
  expect(Math.max(...marks(young, '#2fbf71').map(x => x.left))).toBeLessThan(21 / PER_CELL)
})

test('a state label stays the same text while its seconds count', async () => {
  expect(stateWords('reasoning 65s (events are sparse)')).toEqual({ words: 'reasoning', time: '65s' })
  expect(stateWords('reasoning 66s (events are sparse)').words).toBe('reasoning')
  expect(stateWords('connected, no events for 97s')).toEqual({ words: 'connected, no events', time: '97s' })
})

test('a long state label glides, a short one stands still', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('clock.every', () => ({ value: undefined }))
  on('process.run', () => ({ value: { exitCode: 1, stdout: '', stderr: '' } }))
  on('env.get', () => ({ value: 'x' }))
  const units = [
    { name: 'U-EX1', provider: 'kilo', running: true, phase: 'silent', phaseLabel: 'connected, no events for 97s', tokS: 0 },
    { name: 'U-EX2', provider: 'kilo', running: true, phase: 'think', phaseLabel: 'reasoning 3s', tokS: 0 },
  ]
  on('http.fetch', () => ({ value: { ok: true, status: 200, text: JSON.stringify({ providers: [], units }), headers: {} } }))
  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop', props: { ...PANE.props, bodyColumns: 80 } })
  const offsets = async () => (await ui.findAll({ type: 'Box', in: 'board' } as any)).filter(b => b.props.position === 'absolute' && !b.props.backgroundColor).map(b => Number(b.props.left))
  expect((await offsets()).map(Math.abs)).toEqual([0, 0])
  await ui.advance(66 * 60)
  const [long, short] = await offsets()
  expect(long).toBeLessThan(-1)
  expect(Math.abs(short!)).toBe(0)
  await ui.unmount()
})

test('a new state rolls in from below while the old one leaves upward', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('clock.every', () => ({ value: undefined }))
  on('process.run', () => ({ value: { exitCode: 1, stdout: '', stderr: '' } }))
  on('env.get', () => ({ value: 'x' }))
  let phaseLabel = 'reasoning'
  on('http.fetch', () => ({
    value: { ok: true, status: 200, headers: {}, text: JSON.stringify({ providers: [], units: [{ name: 'U-EX1', provider: 'kilo', running: true, phase: 'think', phaseLabel, tokS: 0 }] }) },
  }))
  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop', props: { ...PANE.props, bodyColumns: 80 } })
  const lines = async () => (await ui.findAll({ type: 'Box', in: 'board' } as any)).filter(b => b.props.position === 'absolute' && !b.props.backgroundColor)
  await ui.advance(66 * 3)
  expect((await lines()).length).toBe(1)
  phaseLabel = 'streaming'
  await $.command.run(OPEN)
  await ui.redraw()
  await ui.advance(66 * 3)
  const [leaving, coming] = await lines()
  expect(leaving!.text).toBe('reasoning')
  expect(Number(leaving!.props.top)).toBeLessThan(0)
  expect(coming!.text).toBe('streaming')
  expect(Number(coming!.props.top)).toBeGreaterThan(0)
  await ui.advance(66 * 12)
  const settled = await lines()
  expect(settled.length).toBe(1)
  expect(Math.abs(Number(settled[0]!.props.top))).toBe(0)
  await ui.unmount()
})

test('a provider shows the used share the daemon reports', async ($, on) => {
  const status = JSON.stringify({ providers: [{ id: 'agy', label: 'Antigravity', state: 'ok', usedPct: 28 }], units: [] })
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: status } }))

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop' })

  expect(await ui.find({ type: 'Text', text: /28% used/, in: 'board' } as any)).toBeDefined()
  await ui.unmount()
})

test('an unreachable daemon says so', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('http.fetch', () => ({ value: { status: 500, ok: false, headers: {}, text: '' } }))

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop' })

  expect(await ui.find({ type: 'Text', text: /Not connected/ })).toBeDefined()
  await ui.unmount()
})

const MANY = (count: number) =>
  JSON.stringify({
    providers: [
      { id: 'kilo', label: 'Kilo', state: 'ok' },
      { id: 'zen', label: 'Zen', state: 'ok' },
      { id: 'nvidia', label: 'NVIDIA', state: 'ok' },
    ],
    units: Array.from({ length: count }, (_, i) => ({
      name: `U-EX4.${1000 + i}`,
      provider: ['kilo', 'zen', 'nvidia'][i % 3],
      running: true,
      phase: i % 17 === 5 ? 'silent' : 'stream',
      phaseLabel: i % 17 === 5 ? 'silent 15m' : 'streaming',
      tokS: 20 + (i % 50),
    })),
  })

for (const count of [30, 200]) {
  test(`${count} units draw within the app's bounds, none left out of the count`, async ($, on) => {
    on('command.register', () => ({ value: { command: 'oc' } }))
    on('store.get', () => ({ value: undefined }))
    on('store.set', () => ({ value: undefined }))
    on('ui.open', () => ({ value: { isPlaced: true } }))
    on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: MANY(count) } }))

    await $.command.run(OPEN)
    const ui = await $.ui.mount({ ...PANE, props: { ...PANE.props, bodyColumns: 190 }, surface: 'desktop' })
    await ui.advance(66 * 90)
    const boxes = await ui.findAll({ type: 'Box', in: 'board' } as any)
    const texts = await ui.findAll({ type: 'Text', in: 'board' } as any)
    const size = JSON.stringify([...boxes, ...texts].map(e => e.props)).length
    console.log(`${count} units: ${boxes.length} boxes, ${texts.length} texts, ${size} characters of props`)
    // the app unmounts a drawing past 100000 characters; stay well under, since a frame is sent 15 times a second
    expect(size).toBeLessThan(60_000)
    await ui.unmount()
  })
}

test('rows are shared out in turn, and units without one are still counted', async ($, on) => {
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('store.get', () => ({ value: undefined }))
  on('store.set', () => ({ value: undefined }))
  on('ui.open', () => ({ value: { isPlaced: true } }))
  on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: MANY(200) } }))
  expect(shareRows([50, 3, 1], 10)).toEqual([6, 3, 1])
  expect(shareRows([2, 1], 20)).toEqual([2, 1])

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, props: { ...PANE.props, bodyColumns: 190 }, surface: 'desktop' })
  expect(await ui.find({ type: 'Text', text: /\+58 more/, in: 'board' } as any)).toBeDefined()
  // the silent units are among those with a row
  expect(await ui.find({ type: 'Text', text: /X4\.1005/, in: 'board' } as any)).toBeDefined()
  await ui.unmount()
})

test('a short pane gives up rows, longest lanes first, until it fits', async () => {
  expect(fitRows([20, 1], 1, 40, 3, 1, 30)).toEqual({ shown: [20, 1], gap: 1, isFlat: false })
  // 12 rows: two titles, a line of dots, the idle line and 8 units
  expect(fitRows([20, 1], 1, 12, 3, 1, 30)).toEqual({ shown: [7, 1], gap: 0, isFlat: false })
  // side by side only the tallest lane counts
  expect(fitRows([20, 20], 2, 12, 0, 0, 30).shown).toEqual([10, 10])
  expect(fitRows([20, 9, 4], 1, 3, 2, 1, 30)).toEqual({ shown: [0, 0, 0], gap: 0, isFlat: true })
})

for (const bodyRows of [8, 2]) {
  test(`a pane ${bodyRows} rows high still counts every unit`, async ($, on) => {
    on('command.register', () => ({ value: { command: 'oc' } }))
    on('store.get', () => ({ value: undefined }))
    on('store.set', () => ({ value: undefined }))
    on('ui.open', () => ({ value: { isPlaced: true } }))
    on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: MANY(30) } }))

    await $.command.run(OPEN)
    const ui = await $.ui.mount({ ...PANE, props: { ...PANE.props, bodyColumns: 190, scroll: { offset: 0, bodyRows } }, surface: 'desktop' })
    // 10 units a lane: 8 rows hold the title, 6 of them and the dots; 2 rows hold only the title and the dots
    expect(await ui.find({ type: 'Text', text: bodyRows === 8 ? /\+4 more/ : /\+10 more/, in: 'board' } as any)).toBeDefined()
    await ui.unmount()
  })
}

test('a pane left as a widget is asked for as a widget the next time it opens', async ($, on) => {
  let saved: unknown
  const asked: (string | undefined)[] = []
  on('command.register', () => ({ value: { command: 'oc' } }))
  on('ui.open', (_$, e) => {
    asked.push(e.placement)
    return { value: { isPlaced: true } }
  })
  on('http.fetch', () => ({ value: { status: 200, ok: true, headers: {}, text: STATUS } }))
  on('store.get', () => ({ value: saved }))
  on('store.set', (_$, e) => {
    saved = e.value
    return { value: undefined }
  })

  await $.command.run(OPEN)
  const ui = await $.ui.mount({ ...PANE, surface: 'desktop', props: { ...PANE.props, placement: 'widget' } })
  await $.command.run(OPEN)
  await $.command.run(OPEN)
  expect(saved).toBe('widget')
  expect(asked[0]).toBeUndefined()
  expect(asked.at(-1)).toBe('widget')
  await ui.unmount()
})
