package com.seanti.gphotosfreer

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test

/** Uploads one real file. Runs only when GPF_LIVE_SIGN_IN and GPF_LIVE_FILE (file paths) are set. */
class LiveUploadTest {
    @Test
    fun uploadsForReal() {
        val signIn = File(System.getenv("GPF_LIVE_SIGN_IN") ?: return).readText().trim()
        val file = File(System.getenv("GPF_LIVE_FILE") ?: return)
        val http = HttpClient(OkHttp)
        val media = object : LocalMedia {
            override val name = file.name
            override val size = file.length()
            override val modifiedSeconds = file.lastModified() / 1000
            override suspend fun sha1(): ByteArray = MessageDigest.getInstance("SHA-1").digest(file.readBytes())
            override fun open() = file.inputStream().toByteReadChannel()
        }
        val result = runBlocking { PhotosUploader(http, GoogleAccount(http, signIn)).upload(media) }
        check(!result.alreadyThere)
        File(file.path + ".key").writeText(result.mediaKey)
    }
}
