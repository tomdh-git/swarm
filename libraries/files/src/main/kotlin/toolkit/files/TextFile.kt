package toolkit.files

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Text files shared with programs in other languages: any newline is read as "\n", the platform's is written, and a
 * file is always written in place (replacing it would break a hard link to it).
 */
object TextFile {
    fun newlines(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    /** UTF-8; `onError` says what to do with bytes that are not */
    fun read(file: File, onError: CodingErrorAction = CodingErrorAction.REPORT): String {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(onError).onUnmappableCharacter(onError)
        return newlines(decoder.decode(ByteBuffer.wrap(file.readBytes())).toString())
    }

    fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeBytes(onDisk(text))
    }

    fun append(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.appendBytes(onDisk(text))
    }

    private fun onDisk(text: String) = text.replace("\n", System.lineSeparator()).toByteArray()
}
