package swarm.service.session

import java.io.File

/** OCMCP_ALLOWED_DIRECTORIES (comma separated) limits where sessions may be created; unset allows every folder. */
object DirectoryAllowListService {
    fun require(directory: String, allowList: String? = System.getenv("OCMCP_ALLOWED_DIRECTORIES")) {
        val allowed = allowList?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (allowed.isEmpty()) return

        val wanted = normalized(directory)
        val isInside = allowed.map { normalized(it) }.any { wanted == it || wanted.startsWith("$it/") }
        kotlin.require(isInside) { "Directory not allowed by workspace allowlist: $directory" }
    }

    private fun normalized(path: String) =
        File(path).absoluteFile.normalize().path.replace('\\', '/').trimEnd('/').lowercase()
}
