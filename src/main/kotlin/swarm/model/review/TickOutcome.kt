package swarm.model.review

import kotlinx.coroutines.*

sealed interface TickOutcome {
    data class Ticked(val id: String, val expand: Boolean = false) : TickOutcome
    /** the unit says finished, the machine check disagrees */
    data class Failed(val id: String, val why: String) : TickOutcome
    /** finished, but nothing a program can verify */
    data class NeedsLook(val id: String) : TickOutcome
    data object Skipped : TickOutcome
}
