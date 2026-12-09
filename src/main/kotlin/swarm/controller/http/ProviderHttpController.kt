package swarm.controller.http

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import toolkit.http.HttpController
import toolkit.http.Routes
import toolkit.http.fail
import toolkit.http.ok
import swarm.manager.ProviderManager

/** Changing providers while the daemon runs. */
class ProviderHttpController(
    private val providerManager: ProviderManager,
) : HttpController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun Routes.routes() {
        // {"id", "enabled"?, "max"?, "signIn"?} for a command-line tool
        post("/provider") {
            val maximum = number("max")?.toInt()
            val configured = text("id")?.let { providerManager.configureTool(it, flag("enabled"), maximum, flag("signIn")) } ?: false
            if (!configured) fail("id must be an external provider")
            ok()
        }

        post("/rotate") {
            scope.launch { providerManager.rotateAccount("operator request") }
            ok()
        }
    }
}
