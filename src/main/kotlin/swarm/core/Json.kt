package swarm.core

import kotlinx.serialization.json.*

val JSON = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

// ---- JsonElement accessors (the only place that touches untyped JSON)
fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
fun JsonObject.sub(k: String): JsonObject? = this[k] as? JsonObject
fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray

// ---- domain types
