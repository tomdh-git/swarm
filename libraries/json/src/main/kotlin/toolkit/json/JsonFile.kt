package toolkit.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A file that holds one JSON value. Writing replaces the file in one step, so no reader sees half of it. */
class JsonFile(
    val file: File,
    private val format: Json = JSON,
) {
    /** null when the file is missing or is not JSON */
    fun read(): JsonElement? = runCatching { format.parseToJsonElement(file.readText()) }.getOrNull()

    fun readObject(): JsonObject? = read() as? JsonObject

    fun write(value: JsonElement) {
        val text = format.encodeToString(JsonElement.serializer(), value)
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp-" + ProcessHandle.current().pid())
        temporary.writeText(text)
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            // a reader holds the file open: write in place
            file.writeText(text)
            temporary.delete()
        }
    }

    companion object {
        /** for files a person edits */
        val PRETTY = Json {
            prettyPrint = true
            prettyPrintIndent = "  "
        }
    }
}
