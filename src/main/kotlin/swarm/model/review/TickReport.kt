package swarm.model.review

import kotlinx.coroutines.*

data class TickReport(val at: Long, val ticked: List<String>, val failed: List<String>, val review: List<String>, val lines: List<String>) {
    val text get() = lines.joinToString("\n")
}
