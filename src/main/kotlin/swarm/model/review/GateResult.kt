package swarm.model.review

/** What the compile gate said about an item. */
sealed interface GateResult {
    data class Passed(val line: String) : GateResult

    data class Failed(val line: String) : GateResult

    /** no verdict (crashed, killed, printed nothing): never cached, never turned into a hint, simply run again later */
    data class Crashed(val detail: String) : GateResult
}

data class GateRun(val result: GateResult, val stdout: String, val stderr: String)
