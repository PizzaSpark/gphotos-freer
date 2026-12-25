package com.seanti.gphotosfreer

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UploadTest {
    private val signIn = "androidId=1&Email=a%40gmail.com&service=x&source=android&Token=fake"
    private val media = object : LocalMedia {
        override val name = "a.jpg"
        override val size = 3L
        override val modifiedSeconds = 1700000000L
        override suspend fun sha1() = ByteArray(20) { 7 }
        override fun open() = ByteReadChannel(byteArrayOf(1, 2, 3))
    }

    @Test
    fun protoMatchesTheStandard() {
        // 150 as a varint is 96 01: the example in protobuf's own documentation.
        assertContentEquals(byteArrayOf(0x08, 0x96.toByte(), 0x01), ProtoWriter().int(1, 150).toByteArray())
        val nested = ProtoWriter().int(5, 1).message(1) { string(3, "no").message(2) { string(1, "key") } }.toByteArray()
        assertEquals("key", nested.protoField(1, 2, 1)?.decodeToString())
        assertNull(nested.protoField(1, 9))
        assertFailsWith<IllegalArgumentException> { byteArrayOf(0x0A, 0x7F, 1).protoField(1) }
    }

    @Test
    fun uploadsInOrderAsPixel() = runTest {
        val steps = mutableListOf<String>()
        var sent = byteArrayOf()
        var commit = byteArrayOf()
        val http = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            steps += request.method.value + " " + path.substringAfterLast('/')
            if (!path.endsWith("/auth")) assertEquals("Bearer short", request.headers["Authorization"])
            when {
                path.endsWith("/auth") -> respond("Auth=short\nExpiry=99999999999")
                path.endsWith("/5084965799730810217") -> respond(ProtoWriter().message(1) {}.toByteArray())
                request.method.value == "POST" && path.endsWith("/interactive") -> respond("", headers = headersOf("X-GUploader-UploadID", "id1"))
                request.method.value == "PUT" -> {
                    assertEquals("id1", request.url.parameters["upload_id"])
                    sent = request.body.toByteArray()
                    respond(ProtoWriter().int(1, 2).string(2, "receipt").toByteArray())
                }
                else -> {
                    commit = request.body.toByteArray()
                    respond(ProtoWriter().message(1) { message(3) { string(1, "KEY") } }.toByteArray())
                }
            }
        })
        val result = PhotosUploader(http, GoogleAccount(http, signIn)).upload(media)
        assertEquals("KEY", result.mediaKey)
        assertEquals(listOf("POST auth", "POST 5084965799730810217", "POST interactive", "PUT interactive", "POST 16538846908252377752"), steps)
        assertContentEquals(byteArrayOf(1, 2, 3), sent)
        assertEquals("Pixel XL", commit.protoField(2, 3)?.decodeToString())
        assertEquals("receipt", commit.protoField(1, 1, 2)?.decodeToString())
    }

    @Test
    fun saysWhenGoogleRefuses() = runTest {
        val refused = HttpClient(MockEngine { respond("Error=BadAuthentication", HttpStatusCode.Forbidden) })
        val e = assertFailsWith<SignInException> { GoogleAccount.signIn(refused, "a@gmail.com", "code") }
        assertTrue("BadAuthentication" in e.message.orEmpty())
    }
}
