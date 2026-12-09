package swarm.client.commandline

/** What a command-line tool's error text means. */
object CommandLineErrorClassifier {
    private val QUOTA = pattern("usage limit|quota|resource[_ ]?exhausted|rate[_ -]?limit|too many requests|\\b429\\b|capacity|hit your limit|limit reached")
    private val USED_UP = pattern("usage limit|quota (exceeded|exhausted|reached)|exhausted your|weekly|monthly|upgrade to|hit your limit")
    private val SIGN_IN = pattern("authentication required|not logged in|\\b401\\b|please (sign|log) ?in")
    private val DENIED = pattern("soft.?den|permission.{0,40}den|requires approval|not permitted to run")

    /** a rate or quota limit of any kind */
    fun isLimit(error: String) = QUOTA.containsMatchIn(error)

    /** the quota itself is gone, not just too many requests at once */
    fun isUsedUp(error: String) = USED_UP.containsMatchIn(error)

    fun needsSignIn(error: String) = SIGN_IN.containsMatchIn(error)

    /** the tool refused a tool call because nobody could approve it */
    fun isDenied(error: String) = DENIED.containsMatchIn(error)

    private fun pattern(text: String) = Regex(text, RegexOption.IGNORE_CASE)
}
