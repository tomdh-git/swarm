export type Provider = {
  id: string
  /** the column heading; the daemon names every provider it manages */
  label?: string
  state: string
  usedPct?: number
  retryAt?: number
  resetAt?: number
  note?: string
}

export type Thread = {
  name: string
  provider: string
  isRunning: boolean
  quietSeconds: number
  doing: string
  file: string
  /** estimated tokens/s streaming in right now, tokens streamed so far (thousands), seconds since the last streamed chunk (-1 never) */
  tokS: number
  tokK: number
  lastDeltaS: number
  /** what the unit is really doing, from opencode's events: stream, think, tool, wait, retry, silent, unknown, idle, backoff, paused */
  phase: string
  phaseLabel: string
}

export type Snapshot = {
  error?: string
  providers: Provider[]
  threads: Thread[]
}

/** Antigravity's weekly quota, as `agy -p /usage` reports it */
export type Quota = {
  usedPct: number
}

declare module 'claude-code' {
  interface PluginState {
    'oc-dashboard': {
      snapshot: Shaped<Snapshot | null>
      quota: Shaped<Quota | null>
    }
  }
}
