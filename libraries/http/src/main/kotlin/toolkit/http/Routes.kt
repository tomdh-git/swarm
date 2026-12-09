package toolkit.http

typealias RouteHandler = suspend HttpCall.() -> HttpAnswer

/** A group of endpoints. Each controller lists its own. */
interface HttpController {
    fun Routes.routes()
}

/** The endpoint table: `get("/health") { ok() }`. */
class Routes(controllers: List<HttpController>) {
    private val gets = HashMap<String, RouteHandler>()
    private val posts = HashMap<String, RouteHandler>()

    init {
        for (controller in controllers) with(controller) { routes() }
    }

    fun get(path: String, handler: RouteHandler) {
        gets[path] = handler
    }

    fun post(path: String, handler: RouteHandler) {
        posts[path] = handler
    }

    /** a POST to a read-only endpoint reads it */
    fun find(method: String, path: String): RouteHandler? =
        if (method == "POST") posts[path] ?: gets[path] else gets[path]
}
