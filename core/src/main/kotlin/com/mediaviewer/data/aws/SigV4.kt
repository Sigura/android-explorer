package com.mediaviewer.data.aws

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/**
 * AWS Signature Version 4 (the `Authorization` header), as botocore's `SigV4Auth` computes it; checked against
 * botocore's copy of the AWS test suite (tests/unit/auth/aws4_testsuite).
 */
object SigV4 {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun amzDate(epochMs: Long): String = DATE.format(Instant.ofEpochMilli(epochMs))

    /**
     * [path] as sent (each segment already [uriEncode]d), [query] not encoded, [headers] every header to sign (host and
     * x-amz-date at least), [amzDate] the x-amz-date value.
     */
    fun authorization(
        method: String, path: String, query: List<Pair<String, String>>, headers: Map<String, String>,
        payloadHash: String, creds: AwsCredentials, region: String, service: String, amzDate: String,
    ): String {
        val canonicalHeaders = headers.entries.map { (k, v) -> k.lowercase() to v.trim().replace(Regex("\\s+"), " ") }.sortedBy { it.first }
        val signed = canonicalHeaders.joinToString(";") { it.first }
        val canonicalQuery = query.map { (k, v) -> uriEncode(k, slash = true) to uriEncode(v, slash = true) }
            .sortedWith(compareBy({ it.first }, { it.second })).joinToString("&") { (k, v) -> "$k=$v" }
        val request = listOf(method, path, canonicalQuery, canonicalHeaders.joinToString("") { (k, v) -> "$k:$v\n" }, signed, payloadHash).joinToString("\n")
        val scope = "${amzDate.take(8)}/$region/$service/aws4_request"
        val toSign = listOf("AWS4-HMAC-SHA256", amzDate, scope, sha256Hex(request.toByteArray())).joinToString("\n")
        var key = hmac("AWS4${creds.secretAccessKey}".toByteArray(), amzDate.take(8))
        for (part in listOf(region, service, "aws4_request")) key = hmac(key, part)
        val signature = hmac(key, toSign).hex()
        return "AWS4-HMAC-SHA256 Credential=${creds.accessKeyId}/$scope, SignedHeaders=$signed, Signature=$signature"
    }

    /** RFC 3986: letters, digits and `-._~` stay, every other byte of the UTF-8 is `%XX`; `/` too with [slash]. */
    fun uriEncode(s: String, slash: Boolean): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-._~" || (ch == '/' && !slash)) append(ch) else append("%%%02X".format(c))
        }
    }

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())
}
