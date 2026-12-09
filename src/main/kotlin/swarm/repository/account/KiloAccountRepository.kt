package swarm.repository.account

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import swarm.model.account.KiloAccount
import swarm.model.account.KiloAccountList
import swarm.support.Settings
import toolkit.json.JsonFile
import toolkit.json.arr
import toolkit.json.jsonOf
import toolkit.json.obj
import toolkit.json.str
import toolkit.json.sub
import java.io.File

/** The Kilo multi-account store shared with the MCP bridge: accounts.json and state.json. */
object KiloAccountRepository {
    private val directory = File(
        System.getenv("OCMCP_KILO_STORE_DIR") ?: File(Settings.HOME, ".config/opencode/kilo-multi-account").path,
    )
    private val accountsFile = storeFile("OCMCP_KILO_ACCOUNTS_PATH", "accounts.json")
    private val stateFile = storeFile("OCMCP_KILO_STATE_PATH", "state.json")

    fun load(): KiloAccountList {
        val accounts = stored().mapNotNull { entry -> entry.obj()?.let(::toAccount) }
        return KiloAccountList(accounts, state().str("activeAccountId"))
    }

    /** rewrite every stored account through `change` */
    fun update(change: (JsonObject) -> JsonObject) {
        save(stored().map { change(it.jsonObject) })
    }

    fun append(account: JsonObject) {
        save(stored() + account)
    }

    fun setActive(id: String) {
        stateFile.write(JsonObject(state() + ("activeAccountId" to JsonPrimitive(id))))
    }

    private fun toAccount(entry: JsonObject): KiloAccount? {
        val id = entry.str("id") ?: return null
        val credentials = entry.sub("credentials")
        return KiloAccount(
            id = id,
            label = entry.str("label") ?: "",
            enabled = entry["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
            apiKey = if (credentials?.str("type") == "api") credentials.str("key") else null,
            raw = entry,
        )
    }

    private fun document(): JsonObject = accountsFile.readObject() ?: jsonOf("version" to 1, "accounts" to JsonArray(emptyList()))

    private fun state(): JsonObject = stateFile.readObject() ?: jsonOf("version" to 1)

    private fun stored(): List<kotlinx.serialization.json.JsonElement> = document().arr("accounts").orEmpty()

    /** other fields of the file are kept */
    private fun save(accounts: List<kotlinx.serialization.json.JsonElement>) {
        accountsFile.write(JsonObject(document() + ("accounts" to JsonArray(accounts))))
    }

    private fun storeFile(variable: String, name: String) = JsonFile(File(System.getenv(variable) ?: File(directory, name).path))
}
