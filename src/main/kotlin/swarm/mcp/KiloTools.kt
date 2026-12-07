package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.long
import swarm.core.str
import swarm.core.sub
import swarm.opencode.Service
import swarm.providers.KiloAccounts

/** the accounts with their secrets masked, in priority order */
fun kiloStatusReport(): JsonObject {
    val state = KiloAccounts.load()
    val now = System.currentTimeMillis()
    return buildJsonObject {
        state.activeId?.let { put("activeAccountId", it) }
        put("accounts", JsonArray(state.accounts.sortedBy { it.raw.long("priority") ?: 0 }.map { account ->
            val credentials = account.raw.sub("credentials")
            val cooldown = account.raw.long("cooldownUntil")
            buildJsonObject {
                put("id", account.id); put("label", account.label); put("type", credentials?.str("type") ?: "api"); put("enabled", account.enabled)
                put("active", account.id == state.activeId); put("cooldownActive", cooldown != null && cooldown > now)
                cooldown?.let { put("cooldownUntil", it) }
                put("secretHint", Secrets.mask(credentials?.str("key") ?: credentials?.str("access")))
                account.raw.str("lastError")?.let { put("lastError", it) }
            }
        }))
    }
}

/** switch to an account; the running service is started first so that it picks the new key up at once */
private suspend fun switchTo(id: String) {
    runCatching { Service.ensure() }
    KiloAccounts.switchTo(id)
}

/** put the active account on cooldown and switch to the next one that is free */
suspend fun rotateKiloAccount(cooldownMs: Long = 3_600_000): JsonObject {
    val state = KiloAccounts.load()
    val from = state.activeId
    from?.let { KiloAccounts.cool(it, cooldownMs) }
    val next = KiloAccounts.nextAvailable(from) ?: error("All Kilo accounts are in cooldown")
    switchTo(next)
    return ok("from" to json(from), "to" to json(next))
}

fun kiloTools(): List<Tool> = listOf(
    tool("kilo_status", "Show the Kilo accounts: the active one and cooldowns, secrets masked.") { kiloStatusReport() },
    tool("kilo_list_accounts", "List the managed Kilo accounts as JSON (secrets masked).") { kiloStatusReport() },
    tool("kilo_rotate", "Put the active Kilo account on cooldown and switch to the next available one, live in OpenCode.", optionalNumber("cooldownMinutes")) { a ->
        rotateKiloAccount((a.number("cooldownMinutes") ?: 60) * 60_000)
    },
    tool("kilo_switch_account", "Switch the active Kilo account and clear its cooldown.", text("accountId", "Kilo managed account ID")) { a ->
        switchTo(a.required("accountId"))
        ok("accountId" to json(a.required("accountId")), "active" to JsonPrimitive(true))
    },
    tool("kilo_add_account", "Add a Kilo API key to the managed accounts.", text("key", "Kilo API key (masked in output)"), optionalText("label", "Optional label")) { a ->
        val (id, added) = KiloAccounts.add(a.required("key"), a.optional("label"))
        ok("accountId" to json(id), "added" to JsonPrimitive(added), "active" to JsonPrimitive(KiloAccounts.load().activeId == id))
    },
    tool("kilo_clear_cooldown", "Clear the cooldown of one Kilo account, or of all of them.", optionalText("accountId", "Account ID; omit to clear all")) { a ->
        ok("cleared" to JsonPrimitive(KiloAccounts.clearCooldown(a.optional("accountId"))))
    },
)
