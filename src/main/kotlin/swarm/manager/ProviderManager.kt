package swarm.manager

import kotlinx.serialization.json.JsonObject
import swarm.model.provider.OpenCodeProvider
import swarm.model.provider.ProviderStatus
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService

/** Every place a model comes from: the opencode providers and the command-line tools. */
class ProviderManager(
    private val providers: ProviderRegistry,
    private val commandLine: CommandLineWorkerService,
    private val workers: LiveWorkerRepository,
) {
    // ---- lifecycle ----

    suspend fun start() {
        for (provider in providers.all) provider.limit.initialize()
    }

    /** let each limit look after its accounts and worker target */
    suspend fun maintain() {
        for (provider in providers.all) provider.limit.maintain(runningOn(provider), provider.maximum)
    }

    fun restoreCommandLineWorkers() = commandLine.restore()

    suspend fun runCommandLineWorkers() = commandLine.tick()

    // ---- what the dashboard shows ----

    /** one row per provider, the opencode providers first */
    fun statuses(): List<ProviderStatus> =
        providers.all.map { it.status(runningOn(it)) } + commandLine.providerStatuses()

    fun accountSummary(): JsonObject =
        providers.default.limit.accountSummary() ?: JsonObject(emptyMap())

    val defaultCapacity: Int get() = providers.default.capacity

    // ---- operator ----

    suspend fun rotateAccount(reason: String) = providers.default.limit.onLimitReached(reason, true)

    /** false when the id names no command-line tool */
    fun configureTool(id: String, enabled: Boolean?, max: Int?, signIn: Boolean?): Boolean =
        commandLine.configure(id, enabled, max, signIn)

    private fun runningOn(provider: OpenCodeProvider): Int =
        workers.live().count { providers.providerOf(it.name) === provider }
}
