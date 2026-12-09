package swarm.model.opencode

import kotlinx.serialization.json.JsonObject
import swarm.support.Settings
import toolkit.json.str
import toolkit.json.sub
import java.io.File

/** an event as it arrived */
class RawEvent(val type: String, val sessionId: String?, val data: JsonObject)

/** Every opencode event, typed. Anything not listed is `Other` (kept so unknown event types get announced once). */
sealed class OpenCodeEvent(raw: RawEvent) {
    val type: String = raw.type
    val sessionId: String? = raw.sessionId
    val data: JsonObject = raw.data

    // ---- the model at work ----

    /** it is visibly working: refreshes the worker's liveness clock */
    class Activity(raw: RawEvent) : OpenCodeEvent(raw)
    class StepStarted(raw: RawEvent) : OpenCodeEvent(raw)
    class StepFailed(raw: RawEvent) : OpenCodeEvent(raw)
    class Compaction(raw: RawEvent) : OpenCodeEvent(raw)

    // ---- how a turn ended ----

    class ExecutionSucceeded(raw: RawEvent) : OpenCodeEvent(raw)
    class ExecutionInterrupted(raw: RawEvent) : OpenCodeEvent(raw)

    class ExecutionFailed(raw: RawEvent) : OpenCodeEvent(raw) {
        val errorType get() = data.sub("error")?.str("type") ?: ""
        val isQuota get() = QUOTA.containsMatchIn(data.toString())

        /** the provider side is down (a model was withdrawn, nothing serves it): a fresh session cannot help, only waiting can */
        val isProviderOutage get() = OUTAGE.containsMatchIn(data.toString())
    }

    class RetryScheduled(raw: RawEvent) : OpenCodeEvent(raw) {
        val isQuota get() = QUOTA.containsMatchIn(data.toString())
    }

    class BudgetLimit(raw: RawEvent) : OpenCodeEvent(raw)

    // ---- waiting for a person ----

    class FormCreated(raw: RawEvent) : OpenCodeEvent(raw)
    class PermissionAsked(raw: RawEvent) : OpenCodeEvent(raw)

    // ---- the rest ----

    class SessionCreated(raw: RawEvent) : OpenCodeEvent(raw)
    class Synthetic(raw: RawEvent) : OpenCodeEvent(raw)
    class Shutdown(raw: RawEvent) : OpenCodeEvent(raw)
    class Other(raw: RawEvent) : OpenCodeEvent(raw)

    companion object {
        val OUTAGE = Regex(
            "no longer available|no provider serves|model_not_found|temporarily unavailable|overloaded",
            RegexOption.IGNORE_CASE,
        )
        val QUOTA = Regex(
            "provider\\.quota|provider\\.free-limit|provider\\.rate-limit|HTTP 429|Too Many Requests|Rate limit|rate_limit|usage limit",
            RegexOption.IGNORE_CASE,
        )

        /** dropped before anything looks at them */
        val QUIET get() = OpenCodeEventTypes.QUIET

        /** worth one journal line each */
        val NOTED get() = OpenCodeEventTypes.NOTED

        /** the event types that mean one thing each */
        private val BY_TYPE: Map<String, (RawEvent) -> OpenCodeEvent> = mapOf(
            "session.step.started" to ::StepStarted,
            "session.execution.started" to ::StepStarted,
            "session.step.failed" to ::StepFailed,
            "session.execution.succeeded" to ::ExecutionSucceeded,
            "session.execution.failed" to ::ExecutionFailed,
            "session.execution.interrupted" to ::ExecutionInterrupted,
            "session.retry.scheduled" to ::RetryScheduled,
            "provider.budget-limit" to ::BudgetLimit,
            "provider.model-budget-limit" to ::BudgetLimit,
            "form.created" to ::FormCreated,
            "permission.asked" to ::PermissionAsked,
            "session.synthetic" to ::Synthetic,
            "session.created" to ::SessionCreated,
        )

        fun parse(event: JsonObject): OpenCodeEvent {
            val type = event.str("type") ?: ""
            val data = event.sub("data") ?: JsonObject(emptyMap())
            // a form says which session it belongs to inside itself
            val formSession = if (type == "form.created") data.sub("form")?.str("sessionID") else null
            val raw = RawEvent(type, formSession ?: data.str("sessionID"), data)
            return when {
                type in OpenCodeEventTypes.ACTIVITY -> Activity(raw)
                type in BY_TYPE -> BY_TYPE.getValue(type)(raw)
                type.startsWith("session.compaction.") -> Compaction(raw)
                type == "location.shutdown" && concernsTheProject(event) -> Shutdown(raw)
                else -> Other(raw)
            }
        }

        /** opencode unloads any idle folder and says so per folder: only the project folder going away matters */
        private fun concernsTheProject(event: JsonObject): Boolean {
            val directory = event.sub("location")?.str("directory") ?: return true
            return File(directory) == Settings.PROJECT_DIRECTORY
        }
    }
}
