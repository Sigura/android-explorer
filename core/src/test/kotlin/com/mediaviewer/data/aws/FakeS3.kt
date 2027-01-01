package com.mediaviewer.data.aws

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.TreeMap

/**
 * One bucket in memory, answering as S3 does the requests [S3Files] sends: ListObjectsV2 (at most [pageSize] keys a
 * page), HEAD, ranged GET, PUT, CopyObject, DELETE, DeleteObjects and multipart uploads and copies. A body whose
 * SHA-256 isn't the signed one is refused. [deny] refuses a request with AccessDenied; [failPart] fails that part.
 */
class FakeS3(private val pageSize: Int = 1000) : S3Http {
    val objects = TreeMap<String, ByteArray>()
    val types = HashMap<String, String>()
    val uploads = HashMap<String, TreeMap<Int, ByteArray>>()
    val sent = ArrayList<String>()
    var deny: (method: String, key: String, query: Map<String, String>) -> Boolean = { _, _, _ -> false }
    var failPart: Int? = null
    private var nextUpload = 0

    override fun send(method: String, url: String, headers: Map<String, String>, body: S3Body?): S3Response {
        val uri = URI(url)
        val key = URLDecoder.decode(uri.rawPath.removePrefix("/").replace("+", "%2B"), "UTF-8")
        val query = uri.rawQuery?.split('&')?.associate { p -> p.substringBefore('=').let(::dec) to dec(p.substringAfter('=', "")) }.orEmpty()
        val data = body?.readBytes() ?: ByteArray(0)
        sent.add("$method /$key" + if (query.isEmpty()) "" else "?" + query.keys.sorted().joinToString("&"))
        if (headers["x-amz-content-sha256"] != sha256(data)) return error(400, "XAmzContentSHA256Mismatch")
        if (deny(method, key, query)) return error(403, "AccessDenied", "Access Denied")
        return when {
            method == "GET" && key.isEmpty() && query["list-type"] == "2" -> list(query)
            method == "HEAD" -> objects[key]?.let { S3Response(200, mapOf("content-length" to "${it.size}", "last-modified" to "Sun, 01 Dec 2024 09:50:00 GMT"), ByteArray(0)) }
                ?: S3Response(404, emptyMap(), ByteArray(0))
            method == "GET" -> get(key, headers["range"])
            method == "POST" && "delete" in query -> deleteObjects(data, headers)
            method == "POST" && "uploads" in query -> {
                val id = "u${nextUpload++}"
                uploads[id] = TreeMap()
                headers["content-type"]?.let { types[key] = it }
                ok("<InitiateMultipartUploadResult><Bucket>photos</Bucket><Key>$key</Key><UploadId>$id</UploadId></InitiateMultipartUploadResult>")
            }
            method == "POST" && "uploadId" in query -> complete(key, query.getValue("uploadId"), String(data))
            method == "PUT" && "uploadId" in query -> part(query, headers, data)
            method == "PUT" && headers["x-amz-copy-source"] != null -> {
                val source = copySource(headers.getValue("x-amz-copy-source")) ?: return error(404, "NoSuchKey")
                objects[key] = source.copyOf()
                ok("<CopyObjectResult><ETag>\"c\"</ETag></CopyObjectResult>")
            }
            method == "PUT" -> {
                objects[key] = data
                headers["content-type"]?.let { types[key] = it }
                S3Response(200, mapOf("etag" to "\"${sha256(data).take(8)}\""), ByteArray(0))
            }
            method == "DELETE" && "uploadId" in query -> (if (uploads.remove(query["uploadId"]) != null) S3Response(204, emptyMap(), ByteArray(0)) else error(404, "NoSuchUpload"))
            method == "DELETE" -> {
                objects.remove(key)
                S3Response(204, emptyMap(), ByteArray(0))
            }
            else -> error(400, "NotImplemented")
        }
    }

    private fun list(q: Map<String, String>): S3Response {
        val prefix = q["prefix"].orEmpty()
        val delimiter = q["delimiter"]
        val max = minOf(q["max-keys"]?.toInt() ?: 1000, pageSize)
        val after = q["continuation-token"]
        val keys = objects.keys.filter { it.startsWith(prefix) && (after == null || it > after) }
        val contents = ArrayList<String>()
        val prefixes = LinkedHashSet<String>()
        var last: String? = null
        var truncated = false
        for (k in keys) {
            val rest = k.removePrefix(prefix)
            val common = delimiter?.let { d -> rest.indexOf(d).takeIf { it >= 0 }?.let { prefix + rest.substring(0, it + d.length) } }
            if (common != null && common in prefixes) {
                last = k
                continue
            }
            if (contents.size + prefixes.size == max) {
                truncated = true
                break
            }
            if (common != null) prefixes.add(common) else contents.add(k)
            last = k
        }
        val xml = "<ListBucketResult><Name>photos</Name><EncodingType>url</EncodingType><IsTruncated>$truncated</IsTruncated>" +
            (if (truncated) "<NextContinuationToken>${enc(last!!)}</NextContinuationToken>" else "") +
            contents.joinToString("") { "<Contents><Key>${enc(it)}</Key><LastModified>2026-12-01T10:00:00.000Z</LastModified><Size>${objects.getValue(it).size}</Size></Contents>" } +
            prefixes.joinToString("") { "<CommonPrefixes><Prefix>${enc(it)}</Prefix></CommonPrefixes>" } + "</ListBucketResult>"
        return ok(xml)
    }

    private fun get(key: String, range: String?): S3Response {
        val data = objects[key] ?: return error(404, "NoSuchKey")
        if (range == null) return S3Response(200, emptyMap(), data)
        val (from, to) = range.removePrefix("bytes=").split('-').map { it.toLong() }
        if (from >= data.size) return error(416, "InvalidRange")
        return S3Response(206, emptyMap(), data.copyOfRange(from.toInt(), minOf(to + 1, data.size.toLong()).toInt()))
    }

    private fun part(q: Map<String, String>, headers: Map<String, String>, data: ByteArray): S3Response {
        val parts = uploads[q["uploadId"]] ?: return error(404, "NoSuchUpload")
        val n = q.getValue("partNumber").toInt()
        if (n == failPart) return error(500, "InternalError")
        val copied = headers["x-amz-copy-source"]?.let { source ->
            val whole = copySource(source) ?: return error(404, "NoSuchKey")
            val (from, to) = headers.getValue("x-amz-copy-source-range").removePrefix("bytes=").split('-').map { it.toInt() }
            whole.copyOfRange(from, to + 1)
        }
        parts[n] = copied ?: data
        val tag = "\"p$n\""
        return if (copied != null) ok("<CopyPartResult><ETag>$tag</ETag></CopyPartResult>") else S3Response(200, mapOf("etag" to tag), ByteArray(0))
    }

    private fun complete(key: String, id: String, xml: String): S3Response {
        val parts = uploads.remove(id) ?: return error(404, "NoSuchUpload")
        val named = Regex("<PartNumber>(\\d+)</PartNumber><ETag>\"p(\\d+)\"</ETag>").findAll(xml).toList()
            .map { m -> m.groupValues[1].toInt().also { if (it != m.groupValues[2].toInt()) return error(400, "InvalidPart") } }
        if (named != parts.keys.toList()) return ok("<Error><Code>InvalidPart</Code><Message>parts $named, uploaded ${parts.keys}</Message></Error>")
        objects[key] = parts.values.fold(ByteArray(0)) { a, b -> a + b }
        return ok("<CompleteMultipartUploadResult><Key>$key</Key></CompleteMultipartUploadResult>")
    }

    private fun deleteObjects(data: ByteArray, headers: Map<String, String>): S3Response {
        if (headers["content-md5"] != Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(data))) return error(400, "InvalidDigest")
        val keys = Regex("<Key>(.*?)</Key>").findAll(String(data)).map { it.groupValues[1].replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&") }.toList()
        val refused = keys.filter { deny("DELETE", it, emptyMap()) }
        keys.filter { it !in refused }.forEach { objects.remove(it) }
        return ok("<DeleteResult>" + refused.joinToString("") { "<Error><Key>$it</Key><Code>AccessDenied</Code><Message>Access Denied</Message></Error>" } + "</DeleteResult>")
    }

    private fun copySource(s: String): ByteArray? = objects[URLDecoder.decode(s.removePrefix("/photos/").replace("+", "%2B"), "UTF-8")]

    private fun ok(xml: String) = S3Response(200, emptyMap(), xml.toByteArray())

    private fun error(status: Int, code: String, message: String = code) =
        S3Response(status, emptyMap(), "<Error><Code>$code</Code><Message>$message</Message></Error>".toByteArray())

    private fun dec(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
