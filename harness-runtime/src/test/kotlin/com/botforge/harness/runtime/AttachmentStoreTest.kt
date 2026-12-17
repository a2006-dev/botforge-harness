package com.botforge.harness.runtime

import com.botforge.harness.core.Attachment
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ATTACHMENT_SHA_ALGORITHM: String = "SHA-256"
private const val HEX_CHARS: String = "0123456789abcdef"

private fun tempAttachmentDirectory(): File =
    java.nio.file.Files.createTempDirectory("attachments").toFile()

private fun expectedSha256(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance(ATTACHMENT_SHA_ALGORITHM).digest(bytes)
    val builder = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val value = byte.toInt() and 0xFF
        builder.append(HEX_CHARS[value shr 4])
        builder.append(HEX_CHARS[value and 0x0F])
    }
    return builder.toString()
}

private fun sampleAttachment(id: String): Attachment = Attachment(
    id = id,
    kind = "image",
    uri = "platform:media/$id",
    mimeType = "image/png",
)

class FilesAttachmentStoreTest {

    @Test
    fun storeBytesComputesSha256AndSizeAndLocates() = runBlocking<Unit> {
        val directory = tempAttachmentDirectory()
        try {
            val store = FilesAttachmentStore(directory)
            val content = "附件内容 payload".toByteArray(Charsets.UTF_8)
            val stored = store.store(sampleAttachment("att-1"), content)
            assertEquals(expectedSha256(content), stored.sha256)
            assertEquals(content.size.toLong(), stored.sizeBytes)
            assertEquals("image", stored.kind)
            assertEquals("image/png", stored.mimeType)
            assertTrue(stored.path.exists())
            assertEquals(content.size.toLong(), stored.path.length())
            val located = assertNotNull(store.locate("att-1"))
            assertEquals(stored.path.canonicalPath, located.canonicalPath)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun storeSanitizesPathTraversalIds() = runBlocking<Unit> {
        val directory = tempAttachmentDirectory()
        try {
            val store = FilesAttachmentStore(directory)
            val stored = store.store(sampleAttachment("../../etc/pa ss"), byteArrayOf(1, 2, 3))
            assertTrue(stored.path.canonicalPath.startsWith(directory.canonicalPath))
            assertFalse(stored.path.name.contains('/'))
            assertFalse(stored.path.name.contains('\\'))
            assertEquals(directory.canonicalPath, stored.path.parentFile?.canonicalPath)
            assertEquals(stored.path.canonicalPath, store.locate("../../etc/pa ss")?.canonicalPath)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun describeRendersOneLinePerAttachment() {
        val directory = tempAttachmentDirectory()
        try {
            val store = FilesAttachmentStore(directory)
            assertEquals("", store.describe(emptyList()))
            val text = store.describe(
                listOf(
                    Attachment("att-9", "file", "platform:file:9", mimeType = null, sha256 = "abc", sizeBytes = 42L),
                )
            )
            assertTrue(text.contains("att-9"))
            assertTrue(text.contains("[file]"))
            assertTrue(text.contains("size=42"))
            assertTrue(text.contains("mime=unknown"))
            assertTrue(text.contains("sha256=abc"))
            assertEquals(1, text.lines().size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun deleteRemovesFileAndLocateReturnsNull() = runBlocking<Unit> {
        val directory = tempAttachmentDirectory()
        try {
            val store = FilesAttachmentStore(directory)
            store.store(sampleAttachment("att-2"), byteArrayOf(7, 8, 9))
            assertNotNull(store.locate("att-2"))
            assertTrue(store.delete("att-2"))
            assertFalse(store.delete("att-2"))
            assertNull(store.locate("att-2"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun storeFromInputStreamMatchesByteArrayPath() = runBlocking<Unit> {
        val directory = tempAttachmentDirectory()
        try {
            val store = FilesAttachmentStore(directory)
            val content = ByteArray(4096) { index -> (index % 251).toByte() }
            val fromBytes = store.store(sampleAttachment("stream-bytes"), content)
            val fromStream = store.store(sampleAttachment("stream-input"), ByteArrayInputStream(content))
            assertEquals(fromBytes.sha256, fromStream.sha256)
            assertEquals(fromBytes.sizeBytes, fromStream.sizeBytes)
            assertEquals(expectedSha256(content), fromStream.sha256)
            assertTrue(fromStream.path.readBytes().contentEquals(content))
        } finally {
            directory.deleteRecursively()
        }
    }
}
