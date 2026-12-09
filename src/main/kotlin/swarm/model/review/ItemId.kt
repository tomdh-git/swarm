package swarm.model.review

/** A checklist item id, by the kind of machine check that can close it. */
sealed interface ItemId {
    val raw: String
    val unit: String get() = "U-E$raw"
    /** whole function (or its .asm twin): closed by the compile gate */
    data class Lift(override val raw: String, val rva: String) : ItemId { val gateArg get() = "0x$rva" }
    /** one chunk of a big function: range coverage, line density and the compile gate */
    data class Chunk(override val raw: String, val rva: String, val suffix: String) : ItemId { val gateArg get() = "0x$rva$suffix" }
    /** the chunk table of a big function: closed when the table covers the range */
    data class Plan(override val raw: String, val rva: String) : ItemId
    /** everything else needs a person */
    data class Other(override val raw: String) : ItemId

    companion object {
        private val LIFT = Regex("X[1-7]\\.([0-9a-f]+)(?:\\.asm)?")
        private val CHUNK = Regex("X[1-7]\\.([0-9a-f]+)(\\.c\\d+)")
        private val PLAN = Regex("X[1-7]\\.([0-9a-f]+)\\.plan")
        fun parse(raw: String): ItemId =
            LIFT.matchEntire(raw)?.let { Lift(raw, it.groupValues[1]) }
                ?: CHUNK.matchEntire(raw)?.let { Chunk(raw, it.groupValues[1], it.groupValues[2]) }
                ?: PLAN.matchEntire(raw)?.let { Plan(raw, it.groupValues[1]) }
                ?: Other(raw)
    }
}
