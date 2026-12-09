package swarm.service.provider.commandline.codex

import swarm.client.codex.CodexMultiAuthClient
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.readyAt
import swarm.support.Logger
import swarm.support.exec

/** Moves Codex to another stored account, but only when some account still has room. */
class CodexAccountService {
    fun rotateAccount(spec: CommandLineSettings, state: CommandLineState, who: String): Boolean {
        val accounts = CodexMultiAuthClient.usageByAccount() ?: return false
        val now = System.currentTimeMillis()
        state.nextReset = null
        // a window whose reset time has passed counts as empty even if the tool still reports the old figure
        val someHasRoom = accounts.any { windows -> readyAt(windows.filter { it.resetAt <= 0 || it.resetAt > now }) == 0L }
        if (!someHasRoom) {
            state.showFirstReset(accounts, now)
            return false
        }
        val result = exec(spec.rotate, 120_000)
        val said = withoutEmails(result.out + result.err).replace('\n', ' ').trim().takeLast(160)
        Logger.note("ROTATE", who, "codex: exit ${result.code} $said")
        return result.code == 0
    }

    private fun withoutEmails(text: String) = text.replace(Regex("[A-Za-z0-9._%+-]+@"), "***@")
}
