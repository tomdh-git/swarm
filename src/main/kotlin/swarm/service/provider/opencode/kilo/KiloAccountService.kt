package swarm.service.provider.opencode.kilo

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import swarm.client.opencode.OpenCodeCredentialClient
import swarm.client.opencode.OpenCodeServiceClient
import swarm.model.account.KiloAccount
import swarm.repository.account.KiloAccountRepository
import swarm.repository.account.OpenCodeAuthFileRepository
import swarm.support.Logger
import toolkit.json.jsonOf
import toolkit.json.str
import toolkit.text.SecretRedaction
import java.util.UUID

/** Everything that changes the stored Kilo accounts or which one is in use. */
object KiloAccountService {
    private const val PROVIDER_ID = "kilo"
    private val COOLDOWN_FIELDS = setOf("cooldownUntil", "lastError")

    // ---- reading ----

    fun activeId(): String? = KiloAccountRepository.load().activeId

    /** the accounts with their secrets masked, in priority order */
    fun statusReport(): JsonObject {
        val list = KiloAccountRepository.load()
        val now = System.currentTimeMillis()
        val accounts = list.accounts.sortedBy { it.priority }.map { describe(it, list.activeId, now) }
        val activeId = list.activeId?.let { "activeAccountId" to JsonPrimitive(it) }
        return JsonObject(listOfNotNull(activeId).toMap() + jsonOf("accounts" to accounts))
    }

    private fun describe(account: KiloAccount, activeId: String?, now: Long): JsonObject {
        val cooldown = account.cooldownUntil
        val fields = listOfNotNull(
            "id" to account.id,
            "label" to account.label,
            "type" to (account.credentials?.str("type") ?: "api"),
            "enabled" to account.enabled,
            "active" to (account.id == activeId),
            "cooldownActive" to (cooldown != null && cooldown > now),
            cooldown?.let { "cooldownUntil" to it },
            "secretHint" to SecretRedaction.mask(account.credentials?.str("key") ?: account.credentials?.str("access")),
            account.raw.str("lastError")?.let { "lastError" to it },
        )
        return jsonOf(*fields.toTypedArray())
    }

    // ---- switching ----

    /** switch for the operator: the running service is started first so that it picks the new key up at once */
    suspend fun switchTo(id: String) {
        runCatching { OpenCodeServiceClient.ensure() }
        activate(id)
    }

    /** make `id` the active account: state.json, the account's own fields, auth.json, and the credential the running service uses */
    suspend fun activate(id: String) {
        val account = KiloAccountRepository.load().accounts.find { it.id == id } ?: error("Kilo account not found: $id")
        require(account.enabled) { "Kilo account is disabled: $id" }
        val now = System.currentTimeMillis()
        changeAccount(id) { stored ->
            JsonObject(stored - COOLDOWN_FIELDS + jsonOf("lastUsedAt" to now, "updatedAt" to now))
        }
        KiloAccountRepository.setActive(id)
        writeAuthFile(account)
        activateInService(account)
    }

    /** put the active account on cooldown and switch to the next one that is free */
    suspend fun rotate(cooldownMs: Long = 3_600_000): JsonObject {
        val from = activeId()
        from?.let { cool(it, cooldownMs) }
        val next = nextAvailable(except = from) ?: error("All Kilo accounts are in cooldown")
        switchTo(next)
        return jsonOf("ok" to true, "from" to from, "to" to next)
    }

    // ---- adding and cooling ----

    /** add an API key, or find it again: (account id, whether it was new). The first account becomes the active one. */
    suspend fun add(key: String, label: String?): Pair<String, Boolean> {
        val apiKey = key.trim()
        require(apiKey.isNotEmpty()) { "kilo_add_account requires a non-empty key" }
        val list = KiloAccountRepository.load()
        list.accounts.find { it.apiKey == apiKey }?.let { return it.id to false }

        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        KiloAccountRepository.append(
            jsonOf(
                "id" to id,
                "label" to (label ?: "Kilo API key"),
                "enabled" to true,
                "priority" to list.accounts.size,
                "createdAt" to now,
                "updatedAt" to now,
                "credentials" to jsonOf("type" to "api", "key" to apiKey),
            ),
        )
        if (list.activeId == null) activate(id)
        return id to true
    }

    /** how many accounts had a cooldown or an error cleared; null clears all */
    fun clearCooldown(id: String?): Int {
        require(id == null || KiloAccountRepository.load().accounts.any { it.id == id }) { "Kilo account not found: $id" }
        var cleared = 0
        KiloAccountRepository.update { stored ->
            val wanted = id == null || stored.str("id") == id
            if (!wanted || COOLDOWN_FIELDS.none { it in stored }) return@update stored
            cleared++
            JsonObject(stored - COOLDOWN_FIELDS + jsonOf("updatedAt" to System.currentTimeMillis()))
        }
        return cleared
    }

    private fun cool(id: String, ms: Long) {
        val now = System.currentTimeMillis()
        changeAccount(id) { stored ->
            JsonObject(stored + jsonOf("cooldownUntil" to now + ms, "lastError" to "rate limit (rotated)", "updatedAt" to now))
        }
    }

    /** the first enabled account by priority that is not `except` and not cooling */
    private fun nextAvailable(except: String?): String? {
        val now = System.currentTimeMillis()
        return KiloAccountRepository.load().accounts
            .filter { it.enabled && it.id != except && (it.cooldownUntil ?: 0) <= now }
            .minByOrNull { it.priority }
            ?.id
    }

    private fun changeAccount(id: String, change: (JsonObject) -> JsonObject) {
        KiloAccountRepository.update { stored -> if (stored.str("id") == id) change(stored) else stored }
    }

    // ---- telling opencode ----

    private fun writeAuthFile(account: KiloAccount) {
        val credentials = account.credentials ?: return
        val entry =
            if (credentials.str("type") == "api") jsonOf("type" to "api", "key" to (credentials.str("key") ?: ""))
            else credentials
        OpenCodeAuthFileRepository.save(PROVIDER_ID, entry)
    }

    /** the running service ignores auth.json, so find the credential holding this key and activate it (create it when missing) */
    private suspend fun activateInService(account: KiloAccount) {
        val apiKey = account.apiKey ?: return
        try {
            val known = OpenCodeCredentialClient.credentials().find { it.integrationID == PROVIDER_ID && it.key == apiKey }
            if (known == null) {
                OpenCodeCredentialClient.createCredential(PROVIDER_ID, account.label.ifEmpty { "Kilo (bridge)" }, apiKey)
            } else if (!known.active) {
                OpenCodeCredentialClient.activateCredential(known.id)
            }
        } catch (e: Exception) {
            Logger.log("activateInService failed", e.toString().take(100))
        }
    }
}
