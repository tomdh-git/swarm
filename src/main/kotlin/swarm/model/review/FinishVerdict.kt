package swarm.model.review

/** What to do with a unit that says it is finished. `line` is how it is written in the journal. */
sealed class FinishVerdict(val line: String) {
    data object Close : FinishVerdict("VERDICT close")

    data object Resolve : FinishVerdict("VERDICT resolve")

    data class Retry(val problem: String) : FinishVerdict("VERDICT retry: $problem")

    /** nothing to judge: no report, or the gate gave no verdict */
    data class Unjudged(val why: String) : FinishVerdict("VERDICT none: $why")
}
