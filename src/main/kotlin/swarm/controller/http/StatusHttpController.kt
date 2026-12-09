package swarm.controller.http

import toolkit.http.HttpController
import toolkit.http.Routes
import toolkit.http.json
import toolkit.http.ok
import swarm.service.status.StatusService

/** Reading what the daemon is doing. */
class StatusHttpController(
    private val status: StatusService,
    private val events: EventStreamController,
) : HttpController {
    override fun Routes.routes() {
        get("/health") { ok("pid" to ProcessHandle.current().pid()) }
        get("/status") { json(status.snapshot()) }
        get("/journal") { json(status.journal(query("n")?.toIntOrNull() ?: 100)) }
        get("/events") { events.listen() }
    }
}
