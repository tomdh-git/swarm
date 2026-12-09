# Libraries

General-purpose code that knows nothing about swarm. Each folder is a Gradle module and builds `toolkit-<name>.jar`.

| Library | What you get | Uses |
|---|---|---|
| [json](json) | `obj.str("name")`, `jsonOf("ok" to true)`, `JsonFile` (written in one step) | |
| [text](text) | `SecretRedaction`, `head`, `hex` | |
| [files](files) | `TextFile`: text shared with programs in other languages | |
| [process](process) | `ProcessRunner` (time limit, detached), `killTree` | files |
| [events](events) | `TypedEventBus` | |
| [sqlite](sqlite) | `SqliteDatabase`, `TableRepository` | |
| [http](http) | `JsonHttpServer` with a route DSL, `ServerSentEvents`, `JsonHttpClient` | json |
| [mcp](mcp) | `McpServer`, the `toolSet { }` DSL, `McpStdio` | json, text |

A whole server:

```kotlin
class Health : HttpController {
    override fun Routes.routes() {
        get("/health") { ok() }
    }
}

fun main() = JsonHttpServer(port = 8080, controllers = listOf(Health())).serve()
```

A whole MCP server:

```kotlin
val tools = toolSet {
    tool("greet", "Say hello.") {
        val name = text("name", "Whom to greet")
        handle { "hello ${name()}" }
    }
}

fun main() = McpStdio.serve(McpServer(name = "greeter", version = "1.0", tools = tools))
```

To add a library: make `libraries/<name>/build.gradle.kts` and one `library("<name>")` line in `settings.gradle.kts`.
