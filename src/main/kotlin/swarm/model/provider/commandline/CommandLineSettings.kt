package swarm.model.provider.commandline

/** one command-line tool's entry in providers.json */
data class CommandLineSettings(
    val enabled: Boolean,
    /** the operator is at the machine and ready to sign in: the tool may open browser pages */
    val signIn: Boolean,
    val start: Int,
    val max: Int,
    val effort: String,
    val retryEffort: String,
    val model: String?,
    val timeoutMin: Long,
    val extraArgs: List<String>,
    val prefer: List<String>,
    /** the command that switches the tool to another stored account; empty = never switch */
    val rotate: List<String>,
)
