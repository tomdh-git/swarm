package swarm.model.provider

/**
 * Where a worker's model comes from. There are two templates:
 * [swarm.model.provider.OpenCodeProvider] for models reached through opencode, and
 * [swarm.service.provider.commandline.CommandLineProvider] for command-line agents.
 */
interface Provider {
    val id: String
    /** short name for a dashboard column */
    val label: String
    /** full name */
    val title: String

    /** its row in the daemon's status; `activeWorkers` is how many workers it has now */
    fun status(activeWorkers: Int): ProviderStatus
}
