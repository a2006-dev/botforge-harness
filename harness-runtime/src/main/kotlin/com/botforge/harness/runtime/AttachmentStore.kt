package com.botforge.harness.runtime

import com.botforge.harness.core.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

interface AttachmentStore {

    suspend fun store(attachment: Attachment, content: ByteArray): StoredAttachment

    suspend fun store(attachment: Attachment, source: InputStream): StoredAttachment

    fun locate(id: String): File?

    fun describe(attachments: List<Attachment>): String

    suspend fun delete(id: String): Boolean
}

data class StoredAttachment(
    val id: String,
    val kind: String,
    val mimeType: String?,
    val sha256: String,
    val sizeBytes: Long,
    val path: File,
)

class FilesAttachmentStore(
    private val directory: File,
) : AttachmentStore {

    override suspend fun store(attachment: Attachment, content: ByteArray): StoredAttachment =
        store(attachment, content.inputStream())

    override suspend fun store(attachment: Attachment, source: InputStream): StoredAttachment =
        withContext(Dispatchers.IO) {
            ensureDirectory()
            val target = File(directory, safeFileName(attachment.id))
            val digest = MessageDigest.getInstance(SHA256_ALGORITHM)
            target.outputStream().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var read = source.read(buffer)
                while (read >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    read = source.read(buffer)
                }
                output.flush()
            }
            StoredAttachment(
                id = attachment.id,
                kind = attachment.kind,
                mimeType = attachment.mimeType,
                sha256 = digest.digest().toHex(),
                sizeBytes = target.length(),
                path = target,
            )
        }

    override fun locate(id: String): File? {
        val file = File(directory, safeFileName(id))
        return if (file.exists()) file else null
    }

    override fun describe(attachments: List<Attachment>): String {
        if (attachments.isEmpty()) return ""
        return attachments.joinToString("\n") { attachment ->
            "- [${attachment.kind}] id=${attachment.id} " +
                "mime=${attachment.mimeType ?: "unknown"} " +
                "sha256=${attachment.sha256 ?: "-"} " +
                "size=${attachment.sizeBytes ?: -1L}"
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(directory, safeFileName(id))
        val existed = file.exists()
        if (existed) file.delete()
        existed
    }

    private fun ensureDirectory() {
        if (directory.isDirectory) return
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("无法创建附件目录: ${directory.path}")
        }
    }

    private fun safeFileName(id: String): String {
        val builder = StringBuilder(id.length)
        for (ch in id) {
            val keep = ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '#'
            builder.append(if (keep) ch else '_')
        }
        val cleaned = builder.toString().trim().trim('.')
        if (cleaned.isEmpty()) return UUID.randomUUID().toString()
        return cleaned.take(MAX_NAME_CHARS)
    }

    companion object {
        const val MAX_NAME_CHARS: Int = 120
        const val BUFFER_SIZE: Int = 8192
        const val SHA256_ALGORITHM: String = "SHA-256"
    }
}

private fun ByteArray.toHex(): String {
    val builder = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt()
        builder.append(HEX_DIGITS[(value shr 4) and 0x0F])
        builder.append(HEX_DIGITS[value and 0x0F])
    }
    return builder.toString()
}

private const val HEX_DIGITS: String = "0123456789abcdef"
