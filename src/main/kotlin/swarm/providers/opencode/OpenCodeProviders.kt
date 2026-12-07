package swarm.providers.opencode

import swarm.core.Config
import swarm.core.arr
import swarm.core.long
import swarm.core.str
import swarm.opencode.ModelRef
import swarm.opencode.OpenCode
import swarm.providers.ProvidersFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** How one provider reacts to rate limits and quotas. One class per behaviour; a provider picks one with "limits" in providers.json. */
interface LimitPolicy {
    /** no new request on this provider for now */
    val paused: Boolean
    /** every key or the quota is gone: the provider is closed and its units move to the default provider */
    val usedUp: Boolean get() = false
    /** when a used-up provider can work again (epoch ms), if its errors said so */
    val resetAt: Long? get() = null
    /** sessions allowed at the moment, out of the provider's configured maximum */
    fun cap(max: Int): Int = if (usedUp) 0 else max
    /** a unit on this provider hit a quota or rate error (or the operator asked to rotate: `force`) */
    suspend fun onQuota(why: String, force: Boolean = false)
    fun out(running: Int): Boolean = usedUp || (paused && running == 0)
    fun note(): String? = null
    /** background work of the policy, safe to call again and again */
    fun start() {}
}

/** One opencode provider that runs units. */
class OpenCodeProvider(
    val id: String,
    /** short name for a dashboard column, `title` is the full one */
    val label: String,
    val title: String,
    val model: ModelRef,
    val max: Int,
    val limits: LimitPolicy,
    val stallMs: Long,
    /** a session over this many tokens is replaced; the progress file carries the state */
    val ctxMax: Long,
    private val staggerMs: Long,
    /** A/B test: whole-function items whose name hashes below abPct run on abModel instead */
    private val abModel: ModelRef?,
    private val abPct: Int,
) {
    val cap: Int get() = limits.cap(max)
    /** the provider limits requests or input per minute: only `cap` sessions generate at once, and each keeps its own retry timer */
    val paced: Boolean get() = limits is AdaptiveThreads

    fun modelFor(unit: String): ModelRef = if (inTrial(unit)) abModel!! else model
    fun arm(unit: String): String = if (inTrial(unit)) "$id-ab" else id
    private fun inTrial(unit: String) = abModel != null && SINGLE.matches(unit) && Math.floorMod(unit.hashCode(), 100) < abPct

    private val sendLock = Mutex()
    private var lastSend = 0L
    /** space this provider's sends out: sessions starting at the same instant read as a burst, which the provider answers with 429 */
    suspend fun pace() {
        if (staggerMs <= 0) return
        sendLock.withLock { val wait = lastSend + staggerMs - System.currentTimeMillis(); if (wait > 0) delay(wait); lastSend = System.currentTimeMillis() }
    }

    private companion object { val SINGLE = Regex("^U-EX[0-9][.][0-9a-f]+$") }
}

/** Every provider, in the order free slots are filled, and which unit runs on which. The first one is the default (Kilo).
 *  Built-in providers are below; "providers" in providers.json changes them by id or adds more. Read once, at start. */
object OpenCodeProviders {
    private fun builtIn(maxrun: Int) = listOf(
        buildJsonObject { put("id", "kilo"); put("label", "Kilo"); put("title", "Kilo"); put("provider", "kilo"); put("model", "kilo-auto/free"); put("max", maxrun); put("limits", "kilo-keys") },
        buildJsonObject { put("id", "zen"); put("label", "Zen"); put("title", "OpenCode Zen"); put("provider", "opencode"); put("model", "deepseek-v4.1-flash-free"); put("max", 0); put("limits", "rotate-keys") },
    )

    /** the built-in definitions overlaid with the configured ones (same id: field by field), then the new ones in file order */
    fun definitions(root: JsonObject, maxrun: Int): List<JsonObject> {
        val configured = root.arr("opencode")?.mapNotNull { it as? JsonObject }.orEmpty()
        val all = LinkedHashMap<String, JsonObject>()
        for (d in builtIn(maxrun) + configured) {
            val id = requireNotNull(d.str("id")) { "a provider without an id: $d" }
            all[id] = JsonObject(all[id].orEmpty() + d)
        }
        return all.values.toList()
    }

    fun build(d: JsonObject): OpenCodeProvider {
        val id = d.str("id")!!
        val provider = requireNotNull(d.str("provider")) { "provider $id needs \"provider\" (the opencode provider id)" }
        val model = ModelRef(requireNotNull(d.str("model")) { "provider $id needs \"model\"" }, provider, d.str("variant") ?: "default")
        val max = (d.long("max") ?: 0).toInt()
        val label = d.str("label") ?: id
        val limits = when (val kind = d.str("limits") ?: "adaptive") {
            "kilo-keys" -> KiloKeyPool
            "rotate-keys" -> KeyRotation(id, label, provider)
            "adaptive" -> AdaptiveThreads(id, max, (d.long("start") ?: max.toLong()).toInt())
            else -> error("provider $id: unknown limits \"$kind\" (kilo-keys, rotate-keys, adaptive)")
        }
        return OpenCodeProvider(id, label, d.str("title") ?: label, model, max, limits,
            stallMs = (d.long("stallS")?.times(1000)) ?: Config.STALL_MS,
            ctxMax = (d.long("ctxK")?.times(1000)) ?: Config.CTX_MAX,
            staggerMs = (d.long("staggerS") ?: 0) * 1000,
            abModel = d.str("abModel")?.let { ModelRef(it, provider, d.str("abVariant") ?: "default") },
            abPct = (d.long("abPct") ?: 0).toInt())
    }

    val all: List<OpenCodeProvider> by lazy { definitions(ProvidersFile.read(), Config.MAXRUN).map(::build) }
    val default: OpenCodeProvider get() = all.first()

    /** unit names on each provider but the default one, kept on disk so a restart keeps the assignment */
    private val assigned = ConcurrentHashMap<String, MutableSet<String>>()
    private fun file(id: String) = File(Config.DIR, "ocd-$id-units.txt")
    private fun names(id: String): MutableSet<String> = assigned.getOrPut(id) {
        ConcurrentHashMap.newKeySet<String>().apply { runCatching { addAll(file(id).readLines().filter { it.isNotBlank() }) } }
    }

    fun of(unit: String): OpenCodeProvider = all.drop(1).firstOrNull { unit in names(it.id) } ?: default
    fun isDefault(unit: String): Boolean = of(unit) === default
    @Synchronized fun assign(unit: String, provider: OpenCodeProvider) {
        for (l in all.drop(1)) {
            val set = names(l.id)
            if (if (l === provider) set.add(unit) else set.remove(unit)) runCatching { file(l.id).writeText(set.joinToString("\n")) }
        }
    }
    fun modelFor(unit: String): ModelRef = of(unit).modelFor(unit)
    fun arm(unit: String): String = of(unit).arm(unit)
    fun byProvider(provider: String): OpenCodeProvider? = all.firstOrNull { it.model.providerID == provider }
}
