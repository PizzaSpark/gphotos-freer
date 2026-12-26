package com.seanti.gphotosfreer

import io.ktor.client.HttpClient
import io.ktor.client.plugins.onUpload
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import kotlin.io.encoding.Base64

/** A photo or video on this device. */
interface LocalMedia {
    val name: String
    val size: Long
    val modifiedSeconds: Long
    suspend fun sha1(): ByteArray
    fun open(): ByteReadChannel
}

class UploadResult(val mediaKey: String, val alreadyThere: Boolean)

class UploadException(message: String) : Exception(message)

/**
 * Uploads to Google Photos the way the Photos app on an original Pixel does, which doesn't use storage.
 * The requests follow gpmc (github.com/xob0t/google_photos_mobile_client, MIT, Copyright (c) 2024 xob0t).
 */
class PhotosUploader(private val http: HttpClient, private val account: GoogleAccount) {

    suspend fun upload(media: LocalMedia, onSent: (Long) -> Unit = {}): UploadResult {
        val sha1 = media.sha1()
        find(sha1)?.let { return UploadResult(it, alreadyThere = true) }

        val started = http.post(UPLOAD_URL) {
            photosHeaders()
            header("X-Goog-Hash", "sha1=${Base64.encode(sha1)}")
            header("X-Upload-Content-Length", media.size.toString())
            proto { int(1, 2).int(2, 2).int(3, 1).int(4, 3).int(7, media.size) }
        }.checked("start the upload")
        val uploadId = started.headers["X-GUploader-UploadID"] ?: throw UploadException("Google didn't start the upload.")

        val receipt = http.put(UPLOAD_URL) {
            url.parameters.append("upload_id", uploadId)
            photosHeaders()
            onUpload { sent, _ -> onSent(sent) }
            setBody(object : OutgoingContent.ReadChannelContent() {
                override val contentLength = media.size
                override fun readFrom() = media.open()
            })
        }.checked("send the file").bodyAsBytes()

        val answer = http.post("$DATA_URL/16538846908252377752") {
            photosHeaders()
            header("x-goog-ext-173412678-bin", "CgcIAhClARgC")
            header("x-goog-ext-174067345-bin", "CgIIAg==")
            proto {
                message(1) {
                    bytes(1, receipt)
                    string(2, media.name)
                    bytes(3, sha1)
                    message(4) { int(1, media.modifiedSeconds).int(2, 46000000) }
                    int(7, 3) // original quality
                    int(10, 1)
                }
                message(2) { string(3, "Pixel XL").string(4, "Google").int(5, 28) }
                bytes(3, byteArrayOf(1, 3))
            }
        }.checked("finish the upload").bodyAsBytes()
        val key = answer.protoField(1, 3, 1) ?: throw UploadException("Google rejected the upload.")
        return UploadResult(key.decodeToString(), alreadyThere = false)
    }

    /** Fails when Google can't be reached at all. Any answer is fine. */
    suspend fun reach() { try { find(ByteArray(20)) } catch (_: UploadException) {} }

    /** The library's key for a file with this hash, or null if it isn't there. */
    private suspend fun find(sha1: ByteArray): String? = http.post("$DATA_URL/5084965799730810217") {
        photosHeaders()
        proto { message(1) { message(1) { bytes(1, sha1) }.message(2) {} } }
    }.checked("look for the photo").bodyAsBytes().protoField(1, 2, 2, 1)?.decodeToString()

    private suspend fun HttpRequestBuilder.photosHeaders() {
        header("Authorization", "Bearer ${account.bearer()}")
        header("Accept-Language", "en_US")
        header("User-Agent", "com.google.android.apps.photos/49029607 (Linux; U; Android 9; en_US; Pixel XL; Build/PQ2A.190205.001; Cronet/127.0.6510.5) (gzip)")
    }

    private fun HttpRequestBuilder.proto(build: ProtoWriter.() -> Unit) =
        setBody(ByteArrayContent(ProtoWriter().apply(build).toByteArray(), ContentType("application", "x-protobuf")))

    private fun HttpResponse.checked(step: String) =
        if (status.isSuccess()) this else throw UploadException("Couldn't $step (Google answered ${status.value}).")

    private companion object {
        const val UPLOAD_URL = "https://photos.googleapis.com/data/upload/uploadmedia/interactive"
        const val DATA_URL = "https://photosdata-pa.googleapis.com/6439526531001121323"
    }
}
