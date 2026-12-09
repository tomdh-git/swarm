package swarm.service.session

import swarm.client.opencode.OpenCodeSessionClient
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.ShadowMode

/** Nobody answers questions or permission prompts during a run, so the daemon turns them down. */
object UnattendedReplyService {
    private const val PERMISSION_REPLY =
        "Orchestrator: permission requests are not answered during the run. Use only repo files, bash with python " +
            "tools/sigs/*.py and rdis.exe, and write only docs/progress/*, docs/listings/*, tools/sigs/*. Continue the " +
            "unit without it."

    suspend fun cancelForm(sessionId: String, formId: String, title: String) {
        val reply = "${Settings.NO_QUESTIONS_REPLY} (the form was cancelled automatically: ${title.take(120)})"
        try {
            ShadowMode.act("cancel form") { OpenCodeSessionClient.cancelForm(sessionId, formId, reply) }
            Logger.say("QUESTION auto-cancelled form in", sessionId, title.take(120))
        } catch (e: Exception) {
            Logger.log("form cancel failed", e.toString().take(120))
        }
    }

    suspend fun rejectPermission(sessionId: String, requestId: String) {
        try {
            ShadowMode.act("reject permission") {
                OpenCodeSessionClient.replyPermission(sessionId, requestId, "reject", PERMISSION_REPLY)
            }
            Logger.say("PERMISSION auto-rejected in", sessionId)
        } catch (e: Exception) {
            Logger.log("permission reply failed", e.toString().take(120))
        }
    }
}
