package swarm.model.checklist

import toolkit.text.hex

/** The size in bytes of every function, from docs/data/native_functions.tsv. */
class FunctionSizes(tsv: String) {
    private val byAddress: Map<Long, Long> = buildMap {
        for (line in tsv.split("\n")) {
            val columns = line.split("\t")
            if (!line.startsWith("#") && columns.size > 3) put(hex(columns[0]), hex(columns[1]))
        }
    }

    /** the size for an item id such as X2.e817cf0, or null when the id names no sized function */
    fun of(itemId: String): Long? =
        SIZED_ITEM.matchEntire(itemId)?.let { byAddress[hex(it.groupValues[1])] }

    private companion object {
        val SIZED_ITEM = Regex("X[1-7]\\.([0-9a-f]+)(?:\\.asm)?")
    }
}
