package swarm.model.checklist

import java.time.LocalDate

/** the checklist with a recomputed STATUS block, and the one-line summary of it */
data class ChecklistStatus(val text: String, val summary: String)

/** The STATUS block of the native checklist, worded as tools/checklist_status.py writes it. */
object ChecklistStatusBlock {
    private val SECTION = Regex("## (X\\w+)\\. ")
    private val ITEM = Regex("- \\[( |x)\\] (\\S+) ")
    private val BLOCK = Regex("<!-- STATUS:BEGIN -->[\\s\\S]*?<!-- STATUS:END -->\n")

    private class Section(
        var done: Int = 0,
        var open: Int = 0,
        var liftedBytes: Long = 0,
        var totalBytes: Long? = null,
    )

    /** null for a checklist without the native marker; a null `note` leaves the "Last change" line empty */
    fun update(text: String, sizes: FunctionSizes, note: String?, date: LocalDate): ChecklistStatus? {
        if ("<!-- NATIVE -->" !in text) return null
        val sections = countSections(text, sizes)

        val done = sections.values.sumOf { it.done }
        val open = sections.values.sumOf { it.open }
        val lifted = sections.values.sumOf { it.liftedBytes }
        val total = sections.values.sumOf { it.totalBytes ?: 0 }
        val rows = sections.entries.joinToString("\n") { (name, section) -> row(name, section) }
        val lastChange = if (note != null) "**Last change:** $note" else ""

        val block = "<!-- STATUS:BEGIN -->\n" +
            "## STATUS (auto-updated by tools/checklist_status.py after every tick; last update $date)\n" +
            "**Items: $done done / $open open.** Lifted code (L1, statically complete, liftcheck OK): " +
            "**${lifted / 1024} of ${total / 1024} KB (${percent(lifted, total)}%)**. " +
            "The done state is Native mode over the whole path (X6z); until then this number is the honest progress, " +
            "and nothing is live-verified (L2) before the gates.\n" +
            "$lastChange\n\n" +
            "| Section | done | open | lifted bytes |\n|---|---|---|---|\n" +
            "$rows\n<!-- STATUS:END -->\n"

        return ChecklistStatus(
            text = BLOCK.replace(text) { block },
            summary = "$done done / $open open; lifted ${lifted / 1024}/${total / 1024} KB",
        )
    }

    private fun countSections(text: String, sizes: FunctionSizes): Map<String, Section> {
        val sections = sortedMapOf<String, Section>()
        var current: Section? = null
        for (line in text.split("\n")) {
            val heading = SECTION.matchAt(line, 0)
            if (heading != null) {
                current = sections.getOrPut(heading.groupValues[1]) { Section() }
                continue
            }
            val item = ITEM.matchAt(line, 0) ?: continue
            val section = current ?: continue
            val isDone = item.groupValues[1] == "x"
            if (isDone) section.done++ else section.open++

            val bytes = sizes.of(item.groupValues[2]) ?: continue
            section.totalBytes = (section.totalBytes ?: 0) + bytes
            if (isDone) section.liftedBytes += bytes
        }
        return sections
    }

    private fun row(name: String, section: Section): String {
        val bytes = section.totalBytes
            ?.let { "${section.liftedBytes / 1024} / ${it / 1024} KB (${percent(section.liftedBytes, it)}%)" }
            ?: ""
        return "| $name | ${section.done} | ${section.open} | $bytes |"
    }

    private fun percent(part: Long, whole: Long) = 100 * part / maxOf(whole, 1)
}
