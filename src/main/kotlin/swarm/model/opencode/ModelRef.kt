package swarm.model.opencode

import toolkit.json.jsonOf

/** A model as opencode names it. */
data class ModelRef(
    val id: String,
    val providerID: String,
    val variant: String = "default",
) {
    fun toJson() = jsonOf("id" to id, "providerID" to providerID, "variant" to variant)

    companion object {
        /** "provider/model", "provider:model" or "provider/model:variant" */
        fun parse(reference: String): ModelRef {
            val trimmed = reference.trim()
            val split = trimmed.indexOfFirst { it == '/' || it == ':' }
            if (split < 0) return ModelRef(trimmed, trimmed)

            val provider = trimmed.substring(0, split)
            val rest = trimmed.substring(split + 1)
            return ModelRef(rest.substringBefore(':'), provider, rest.substringAfter(':', "default"))
        }
    }
}
