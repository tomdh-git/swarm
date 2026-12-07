package swarm.mcp

import java.io.File

/** Nothing secret leaves in a tool result. */
object Secrets {
    private val patterns = listOf(
        Regex("(Bearer|Basic)\\s+[A-Za-z0-9\\-._~+/]+=*") to "$1 [redacted]",
        Regex("sk-[A-Za-z0-9]{20,}") to "sk-[redacted]",
        Regex("nvapi-[A-Za-z0-9\\-_]{20,}") to "nvapi-[redacted]",
        Regex("(password|api[_-]?key)([\"']?\\s*[:=]\\s*[\"']?)[^\"'\\s,}]+", RegexOption.IGNORE_CASE) to "$1$2[redacted]",
    )

    fun redact(message: String): String = patterns.fold(message) { text, (pattern, replacement) -> pattern.replace(text, replacement) }

    /** first and last four characters, never the middle */
    fun mask(secret: String?): String = when {
        secret.isNullOrEmpty() -> ""
        secret.length <= 8 -> "****"
        else -> secret.take(4) + "..." + secret.takeLast(4)
    }
}

/** OCMCP_ALLOWED_DIRECTORIES (comma separated) limits where sessions may be created; unset allows every folder. */
fun requireAllowedDirectory(directory: String, allowList: String? = System.getenv("OCMCP_ALLOWED_DIRECTORIES")) {
    val allowed = allowList?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    if (allowed.isEmpty()) return
    fun normal(path: String) = File(path).absoluteFile.normalize().path.replace('\\', '/').trimEnd('/').lowercase()
    val wanted = normal(directory)
    require(allowed.any { wanted == normal(it) || wanted.startsWith(normal(it) + "/") }) { "Directory not allowed by workspace allowlist: $directory" }
}
