package toolkit.text

/** Nothing secret leaves in a tool result. */
object SecretRedaction {
    private val patterns = listOf(
        Regex("(Bearer|Basic)\\s+[A-Za-z0-9\\-._~+/]+=*") to "$1 [redacted]",
        Regex("sk-[A-Za-z0-9]{20,}") to "sk-[redacted]",
        Regex("nvapi-[A-Za-z0-9\\-_]{20,}") to "nvapi-[redacted]",
        Regex("(password|api[_-]?key)([\"']?\\s*[:=]\\s*[\"']?)[^\"'\\s,}]+", RegexOption.IGNORE_CASE) to "$1$2[redacted]",
    )

    fun redact(message: String): String =
        patterns.fold(message) { text, (pattern, replacement) -> pattern.replace(text, replacement) }

    /** first and last four characters, never the middle */
    fun mask(secret: String?): String = when {
        secret.isNullOrEmpty() -> ""
        secret.length <= 8 -> "****"
        else -> secret.take(4) + "..." + secret.takeLast(4)
    }
}
