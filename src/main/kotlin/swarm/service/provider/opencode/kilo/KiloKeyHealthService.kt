package swarm.service.provider.opencode.kilo

import swarm.client.kilo.KiloGatewayClient
import swarm.model.account.KeyAuditResult
import swarm.model.account.KeyProbe
import swarm.model.account.KiloAccountList
import swarm.repository.account.AccountRepository
import swarm.repository.account.KiloAccountRepository
import toolkit.json.jsonOf

/** The keys the pool knows and how each did when it was last tried. */
class KiloKeyHealthService(private val model: () -> String) {
    class Key(
        val id: String,
        val label: String,
        val apiKey: String,
        var coolUntil: Long = 0,
        var fails: Int = 0,
    )

    private val keys = LinkedHashMap<String, Key>()

    val labels: Set<String> get() = keys.keys

    operator fun get(label: String): Key? = keys[label]

    /** read the stored accounts, taking up any new key */
    fun refresh(): KiloAccountList {
        val list = KiloAccountRepository.load()
        for (account in list.accounts) {
            val apiKey = account.apiKey ?: continue
            if (account.enabled && account.label !in keys) keys[account.label] = Key(account.id, account.label, apiKey)
        }
        return list
    }

    /** try one key with a real request, and record the result */
    suspend fun probe(key: Key): Int {
        val status = KiloGatewayClient.probe(key.apiKey, model())
        AccountRepository.save(key.label, key.coolUntil, key.fails, status)
        return status
    }

    /** try every enabled key, one after the other */
    suspend fun probeAll(list: KiloAccountList): List<KeyAuditResult> =
        list.accounts.filter { it.apiKey != null && it.enabled }.mapNotNull { account ->
            keys[account.label]?.let { KeyAuditResult(account.id, account.label, probe(it)) }
        }

    /** keys that can work again */
    fun usableCount(): Int = AccountRepository.findAll().count { it.label in keys && !KeyProbe.refused(it.lastStatus) }

    /** for the status report: no credentials, only health */
    fun report() = AccountRepository.findAll().map {
        jsonOf(
            "label" to it.label,
            "cool_until" to it.coolUntil,
            "fails" to it.fails,
            "last_status" to it.lastStatus,
            "last_probe" to it.lastProbe,
        )
    }
}
