package com.mediaviewer.data.aws

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest

/** One HTTP request to S3; header names in [S3Response.headers] are lower case. Tests put a fake in its place. */
interface S3Http {
    fun send(method: String, url: String, headers: Map<String, String>, body: S3Body? = null): S3Response
}

class S3Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

/** What a PUT or POST sends: [bytes], or [length] bytes of [file] from [offset], read as they are sent. */
class S3Body private constructor(private val bytes: ByteArray?, private val file: File?, private val offset: Long, val length: Long) {
    constructor(bytes: ByteArray) : this(bytes, null, 0L, bytes.size.toLong())
    constructor(file: File, offset: Long, length: Long) : this(null, file, offset, length)

    fun writeTo(out: OutputStream) {
        if (bytes != null) return out.write(bytes)
        RandomAccessFile(file!!, "r").use { f ->
            f.seek(offset)
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = f.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw IOException("${file.path} ended before ${offset + length} bytes")
                out.write(buf, 0, n)
                left -= n
            }
        }
    }

    fun readBytes(): ByteArray = bytes ?: ByteArrayOutputStream(length.toInt()).also(::writeTo).toByteArray()

    fun sha256(): String {
        val md = MessageDigest.getInstance("SHA-256")
        writeTo(DigestOutputStream(OutputStream.nullOutputStream(), md))
        return md.digest().hex()
    }
}

/**
 * [S3Http] over `HttpURLConnection`. Redirects are not followed: a request signed for one region fails in another.
 * An answer read to its end leaves the connection to the JDK's keep-alive cache, so the next request skips the TLS
 * handshake; only a failed one is disconnected.
 */
object UrlS3Http : S3Http {
    override fun send(method: String, url: String, headers: Map<String, String>, body: S3Body?): S3Response {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            for ((k, v) in headers) if (!k.equals("host", ignoreCase = true)) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.length)
                c.outputStream.use(body::writeTo)
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val answer = if (method == "HEAD" || stream == null) ByteArray(0) else stream.use { it.readBytes() }
            val h = c.headerFields.entries.mapNotNull { (k, v) -> k?.lowercase()?.let { it to v.joinToString(",") } }.toMap()
            return S3Response(status, h, answer)
        } catch (e: IOException) {
            c.disconnect()
            throw e
        }
    }
}
