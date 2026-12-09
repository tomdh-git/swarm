package swarm.controller.http

import toolkit.http.HttpAnswer
import toolkit.http.HttpController
import toolkit.http.Routes
import toolkit.http.fail
import toolkit.http.ok
import swarm.manager.ReviewManager
import swarm.model.event.DaemonEvent
import swarm.model.review.TickReport
import swarm.support.EventBus
import swarm.support.Settings
import java.io.File

/** The checklist: ticking finished items, reopening broken ones, recording reviews. */
class ReviewHttpController(
    private val reviewManager: ReviewManager,
) : HttpController {
    override fun Routes.routes() {
        get("/digest") {
            val digest = File(Settings.PROGRESS_DIRECTORY, "DIGEST.md")
            if (!digest.exists()) fail("no digest", status = 404)
            HttpAnswer.Text(digest.readText())
        }

        get("/tick") {
            report(reviewManager.lastReport ?: fail("no pass yet", status = 404))
        }

        // runs a pass now and answers with its report; this takes minutes, every new report is compiled
        post("/tick") {
            if (Settings.SHADOW) fail("shadow mode does not tick")
            report(reviewManager.pass(asked = true))
        }

        // {"item": "X1.abc", "why": "..."}: a ticked item that does not work
        post("/reopen") {
            if (Settings.SHADOW) fail("shadow mode does not write")
            val item = text("item")
            val why = text("why")
            if (item == null || why == null) fail("item and why required")
            ok("reopened" to reviewManager.reopen(item, why))
        }

        // {"note": "...", "reviewed": ["U-E..."]}: record reviews and recompute the checklist's status block
        post("/checklist") {
            if (body == null) fail("json body required")
            if (Settings.SHADOW) fail("shadow mode does not write")
            ok("line" to reviewManager.recordReviews(text("note"), list("reviewed")))
        }

        post("/review") {
            EventBus.emit(DaemonEvent.ReviewRecorded)
            ok()
        }
    }

    private fun report(report: TickReport) = ok(
        "at" to report.at,
        "ticked" to report.ticked,
        "failed" to report.failed,
        "review" to report.review,
        "report" to report.text,
    )
}
