package swarm.model.checklist

/** The checklist's text. Items are lines such as "- [ ] X1.abc LIFT ..."; the rewrites here return new text. */
@JvmInline
value class ChecklistText(private val text: String) {
    fun openIds(): Set<String> = OPEN_ID.findAll(text).mapTo(LinkedHashSet()) { it.groupValues[1] }

    fun counts() = ChecklistCounts(
        done = DONE_LINE.findAll(text).count(),
        open = OPEN_LINE.findAll(text).count(),
    )

    /** the address range an open item states, introduced by `word` ("range" for a chunk, "split" for a plan) */
    fun rangeOf(id: String, word: String): ByteRange? {
        val line = Regex("(?md)^- \\[ \\] ${Regex.escape(id)} .*?$word (0x[0-9a-f]+)\\.\\.(0x[0-9a-f]+)")
        return line.find(text)?.let { ByteRange(it.groupValues[1], it.groupValues[2]) }
    }

    /** item `id` flipped to done with the note appended to its line; null when it is not open */
    fun ticked(id: String, note: String): String? {
        val match = Regex("(?md)^- \\[ \\] ${Regex.escape(id)} (.*)$").find(text) ?: return null
        return text.replaceRange(match.range, "- [x] $id ${match.groupValues[1]} | $note")
    }

    /** done item `id` open again, its DONE note replaced by the reason; null when it is not done */
    fun reopened(id: String, note: String): String? {
        val match = Regex("(?md)^- \\[x\\] ${Regex.escape(id)} (.*)$").find(text) ?: return null
        val description = match.groupValues[1].substringBefore(" | DONE")
        return text.replaceRange(match.range, "- [ ] $id $description | REOPENED $note")
    }

    private companion object {
        val OPEN_ID = Regex("(?md)^- \\[ \\] (\\S+) ")
        val DONE_LINE = Regex("(?md)^- \\[x\\] ")
        val OPEN_LINE = Regex("(?md)^- \\[ \\] ")
    }
}
