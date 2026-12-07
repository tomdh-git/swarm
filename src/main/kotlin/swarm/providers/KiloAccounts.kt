package swarm.providers

import swarm.core.long
import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import swarm.core.arr
import swarm.core.obj
import swarm.core.str
import swarm.core.sub
import swarm.opencode.OpenCode
import kotlinx.serialization.json.*
import java.io.File

/** One managed Kilo account. `raw` is the JSON as stored: we only touch the fields we own, so fields written by other tools survive. */
data class KiloAccount(val id: String, val label: String, val enabled: Boolean, val apiKey: String?, val raw: JsonObject)

/** The Kilo multi-account store shared with the MCP bridge (accounts.json, state.json) plus the auth.json the opencode CLI reads. */
object KiloAccounts {
    private val dir = File(System.getenv("OCMCP_KILO_STORE_DIR") ?: File(Config.HOME, ".config/opencode/kilo-multi-account").path)
    private val accountsFile = File(System.getenv("OCMCP_KILO_ACCOUNTS_PATH") ?: File(dir, "accounts.json").path)
    private val stateFile = File(System.getenv("OCMCP_KILO_STATE_PATH") ?: File(dir, "state.json").path)
    private val authFile = File(System.getenv("OCMCP_AUTH_JSON_PATH") ?: File(Config.HOME, ".local/share/opencode/auth.json").path)

    private fun readObj(f: File, fallback: JsonObject): JsonObject = try { JSON.parseToJsonElement(f.readText()).jsonObject } catch (_: Exception) { fallback }
    private fun writeObj(f: File, o: JsonObject) { f.parentFile.mkdirs(); val tmp = File(f.path + ".tmp-ocd"); tmp.writeText(o.toString()); tmp.renameTo(f).also { if (!it) { f.delete(); tmp.renameTo(f) } } }

    class State(val accounts: List<KiloAccount>, val activeId: String?, val rawAccountsFile: JsonObject, val rawState: JsonObject)
    fun load(): State {
        val af = readObj(accountsFile, buildJsonObject { put("version", 1); put("accounts", JsonArray(emptyList())) })
        val st = readObj(stateFile, buildJsonObject { put("version", 1) })
        val accounts = (af.arr("accounts") ?: JsonArray(emptyList())).mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val cred = o.sub("credentials")
            KiloAccount(o.str("id") ?: return@mapNotNull null, o.str("label") ?: "", o["enabled"]?.jsonPrimitive?.booleanOrNull ?: true, if (cred?.str("type") == "api") cred.str("key") else null, o)
        }
        return State(accounts, st.str("activeAccountId"), af, st)
    }

    /** make `id` the active account: state.json, the account's bookkeeping fields, auth.json, and the credential the RUNNING service uses */
    suspend fun switchTo(id: String) {
        val s = load(); val target = s.accounts.find { it.id == id } ?: error("Kilo account not found: $id")
        require(target.enabled) { "Kilo account is disabled: $id" }
        val now = System.currentTimeMillis()
        val accounts = (s.rawAccountsFile.arr("accounts") ?: JsonArray(emptyList())).map { e ->
            val o = e.jsonObject
            if (o.str("id") != id) e else JsonObject(o.filterKeys { it != "cooldownUntil" && it != "lastError" } + mapOf("lastUsedAt" to JsonPrimitive(now), "updatedAt" to JsonPrimitive(now)))
        }
        writeObj(accountsFile, JsonObject(s.rawAccountsFile + mapOf("accounts" to JsonArray(accounts))))
        writeObj(stateFile, JsonObject(s.rawState + mapOf("activeAccountId" to JsonPrimitive(id))))
        syncAuthJson(target)
        activateInService(target)
    }

    /** rewrite the stored accounts, each through `change` (fields written by other tools survive) */
    private fun rewrite(change: (JsonObject) -> JsonObject) {
        val s = load()
        val accounts = (s.rawAccountsFile.arr("accounts") ?: JsonArray(emptyList())).map { change(it.jsonObject) }
        writeObj(accountsFile, JsonObject(s.rawAccountsFile + mapOf("accounts" to JsonArray(accounts))))
    }

    fun cool(id: String, ms: Long) {
        val now = System.currentTimeMillis()
        rewrite { o -> if (o.str("id") != id) o else JsonObject(o + mapOf("cooldownUntil" to JsonPrimitive(now + ms), "lastError" to JsonPrimitive("rate limit (rotated)"), "updatedAt" to JsonPrimitive(now))) }
    }

    /** the first enabled account by priority that is not `except` and not cooling */
    fun nextAvailable(except: String?): String? {
        val now = System.currentTimeMillis()
        return load().accounts.filter { it.enabled && it.id != except && (it.raw.long("cooldownUntil") ?: 0) <= now }.minByOrNull { it.raw.long("priority") ?: 0 }?.id
    }

    /** how many accounts had a cooldown or an error cleared */
    fun clearCooldown(id: String?): Int {
        require(id == null || load().accounts.any { it.id == id }) { "Kilo account not found: $id" }
        var cleared = 0
        rewrite { o ->
            if ((id != null && o.str("id") != id) || ("cooldownUntil" !in o && "lastError" !in o)) o
            else { cleared++; JsonObject(o.filterKeys { it != "cooldownUntil" && it != "lastError" } + ("updatedAt" to JsonPrimitive(System.currentTimeMillis()))) }
        }
        return cleared
    }

    /** add an API key, or find it again: (account id, whether it was new). The first account becomes the active one. */
    suspend fun add(key: String, label: String?): Pair<String, Boolean> {
        val trimmed = key.trim()
        require(trimmed.isNotEmpty()) { "kilo_add_account requires a non-empty key" }
        val s = load()
        s.accounts.find { it.apiKey == trimmed }?.let { return it.id to false }
        val id = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val account = buildJsonObject {
            put("id", id); put("label", label ?: "Kilo API key"); put("enabled", true); put("priority", s.accounts.size); put("createdAt", now); put("updatedAt", now)
            put("credentials", buildJsonObject { put("type", "api"); put("key", trimmed) })
        }
        val accounts = JsonArray((s.rawAccountsFile.arr("accounts") ?: JsonArray(emptyList())) + account)
        writeObj(accountsFile, JsonObject(s.rawAccountsFile + mapOf("accounts" to accounts)))
        if (s.activeId == null) switchTo(id)
        return id to true
    }

    private fun syncAuthJson(a: KiloAccount) {
        val cred = a.raw.sub("credentials") ?: return
        val payload = if (cred.str("type") == "api") buildJsonObject { put("type", "api"); put("key", cred.str("key") ?: "") } else cred
        val current = readObj(authFile, JsonObject(emptyMap()))
        writeObj(authFile, JsonObject(current + (Config.KILO_PROVIDER to payload)))
    }

    /** opencode keeps its own credential store while running and ignores auth.json, so find the credential holding this key and activate it (create it when missing) */
    private suspend fun activateInService(a: KiloAccount): Boolean {
        val key = a.apiKey ?: return false
        return try {
            val hit = OpenCode.credentials().find { it.integrationID == Config.KILO_PROVIDER && it.key == key }
            if (hit == null) OpenCode.createCredential(Config.KILO_PROVIDER, a.label.ifEmpty { "Kilo (bridge)" }, key) else if (!hit.active) OpenCode.activateCredential(hit.id)
            true
        } catch (e: Exception) { Log.log("activateInService failed", e.toString().take(100)); false }
    }
}
