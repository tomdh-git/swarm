package swarm.opencode

import swarm.core.Config
import swarm.core.arr
import swarm.core.long
import swarm.core.str
import swarm.core.sub
import kotlinx.serialization.json.*
import java.io.File

data class ModelRef(val id: String, val providerID: String, val variant: String = "default")

data class Tokens(val input: Long = 0, val output: Long = 0) { val total get() = input + output }

/** A session as opencode reports it. `generating` is the live signal: session.outcome keeps the LAST outcome between turns, busy-newer-than-idle does not. */
data class Session(
    val id: String, val title: String, val outcome: String?, val tokens: Tokens,
    val created: Long, val updated: Long, val busy: Long, val idle: Long, val archivedAt: Long?, val parentID: String?, val provider: String = "",
) {
    val archived get() = archivedAt != null
    val generating get() = outcome == "running" || busy > idle
    companion object {
        fun parse(o: JsonObject): Session {
            val t = o.sub("time"); val tk = o.sub("tokens")
            return Session(o.str("id") ?: "", o.str("title") ?: "", o.str("outcome"),
                Tokens(tk?.long("input") ?: 0, tk?.long("output") ?: 0),
                t?.long("created") ?: 0, t?.long("updated") ?: 0, t?.long("busy") ?: 0, t?.long("idle") ?: 0, t?.long("archived"), o.str("parentID"), o.sub("model")?.str("providerID") ?: "")
        }
    }
}

enum class Role { USER, ASSISTANT, OTHER }
/** One message of a session context. `content` stays raw JSON (its size is the context estimate); the few fields we act on are typed. */
data class Message(val role: Role, val created: Long, val completed: Long?, val content: JsonArray) {
    val text: String get() = content.mapNotNull { (it as? JsonObject)?.takeIf { p -> p.str("type") == "text" }?.str("text") }.joinToString("\n").trim()
    val usedQuestionTool: Boolean get() = content.any { val p = it as? JsonObject; p?.str("type") == "tool" && Regex("question", RegexOption.IGNORE_CASE).containsMatchIn(p.str("name") ?: "") }
    val approxTokens: Long get() = (content.toString().length / 3.5).toLong()   // chars / 3.5
    companion object {
        fun parse(o: JsonObject) = Message(when (o.str("type")) { "user" -> Role.USER; "assistant" -> Role.ASSISTANT; else -> Role.OTHER },
            o.sub("time")?.long("created") ?: 0, o.sub("time")?.long("completed"), o.arr("content") ?: JsonArray(emptyList()))
    }
}

/** Every opencode event, typed. Anything not listed is `Other` (kept so unknown event types get announced once). */
sealed interface OcEvent {
    val type: String
    val sessionId: String?
    val data: JsonObject

    /** model is visibly working: refreshes the unit's liveness clock */
    data class Activity(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class StepStarted(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class ExecutionSucceeded(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class ExecutionFailed(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent {
        val errorType get() = data.sub("error")?.str("type") ?: ""
        val isQuota get() = QUOTA.containsMatchIn(data.toString())
        /** the provider side is down (a routed model was withdrawn, no provider serves it): a fresh session cannot help, only waiting can */
        val isProviderOutage get() = OUTAGE.containsMatchIn(data.toString())
    }
    data class ExecutionInterrupted(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class RetryScheduled(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent { val isQuota get() = QUOTA.containsMatchIn(data.toString()) }
    data class BudgetLimit(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class FormCreated(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class PermissionAsked(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class StepFailed(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class Synthetic(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class SessionCreated(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class Compaction(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class Shutdown(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent
    data class Other(override val type: String, override val sessionId: String?, override val data: JsonObject) : OcEvent

    companion object {
        val OUTAGE = Regex("no longer available|no provider serves|model_not_found|temporarily unavailable|overloaded", RegexOption.IGNORE_CASE)
        val QUOTA = Regex("provider\\.quota|provider\\.free-limit|provider\\.rate-limit|HTTP 429|Too Many Requests|Rate limit|rate_limit|usage limit", RegexOption.IGNORE_CASE)
        private val ACTIVITY = setOf("session.reasoning.started", "session.reasoning.delta", "session.reasoning.ended", "session.text.started", "session.text.delta", "session.text.ended",
            "session.tool.input.started", "session.tool.input.delta", "session.tool.input.ended", "session.tool.progress", "session.tool.called", "session.tool.success", "session.tool.failed",
            "session.step.first-token", "session.step.streamed", "session.step.ended", "session.usage.updated", "session.compaction.delta")
        /** pure noise: dropped before anything looks at them */
        val QUIET = setOf("session.inbox.enqueued", "session.inbox.delivered", "session.inbox.delivery.changed", "session.instructions.updated", "session.metadata.updated", "session.viewed",
            "session.renamed", "session.model.selected", "session.agent.selected", "session.permissions", "session.shell.started", "session.shell.ended", "shell.created", "shell.exited", "shell.deleted",
            "form.replied", "form.cancelled", "permission.replied", "project.updated", "server.connected", "session.moved", "plugin.updated", "agent.updated", "command.updated", "config.updated",
            "integration.updated", "model.updated", "provider.updated", "reference.updated", "skill.updated", "websearch.updated", "filesystem.changed", "models-dev.refreshed", "worktree.updated",
            "worktree.created", "worktree.deleted", "vcs.updated", "lsp.updated", "ide.updated", "file.edited", "file.watcher.updated")
        /** worth one journal line each */
        val NOTED = setOf("session.deleted", "session.archived", "session.unarchived", "session.revert.staged", "session.revert.committed", "session.revert.cleared", "session.inbox.cancelled",
            "mcp.status.changed", "mcp.resources.changed", "credential.switched", "credential.updated", "worktree.resolved", "vcs.branch.updated")

        fun parse(o: JsonObject): OcEvent {
            val t = o.str("type") ?: ""; val d = o.sub("data") ?: JsonObject(emptyMap()); val sid = d.str("sessionID")
            return when {
                t in ACTIVITY -> Activity(t, sid, d)
                t == "session.step.started" || t == "session.execution.started" -> StepStarted(t, sid, d)
                t == "session.execution.succeeded" -> ExecutionSucceeded(t, sid, d)
                t == "session.execution.failed" -> ExecutionFailed(t, sid, d)
                t == "session.execution.interrupted" -> ExecutionInterrupted(t, sid, d)
                t == "session.retry.scheduled" -> RetryScheduled(t, sid, d)
                t == "provider.budget-limit" || t == "provider.model-budget-limit" -> BudgetLimit(t, sid, d)
                t == "form.created" -> FormCreated(t, d.sub("form")?.str("sessionID") ?: sid, d)
                t == "permission.asked" -> PermissionAsked(t, sid, d)
                t == "session.step.failed" -> StepFailed(t, sid, d)
                t == "session.synthetic" -> Synthetic(t, sid, d)
                t == "session.created" -> SessionCreated(t, sid, d)
                t.startsWith("session.compaction.") && t != "session.compaction.delta" -> Compaction(t, sid, d)
                // opencode unloads any idle folder it has open and says so per folder: only the project folder going away concerns the units
                t == "location.shutdown" && (o.sub("location")?.str("directory")?.let { java.io.File(it) == Config.REPO } != false) -> Shutdown(t, sid, d)
                else -> Other(t, sid, d)
            }
        }
    }
}
