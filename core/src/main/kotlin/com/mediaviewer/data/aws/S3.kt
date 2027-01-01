package com.mediaviewer.data.aws

import com.mediaviewer.data.Json
import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

/** A bucket of a profile's account (spec §5.2 item 10); [region] null when `list-buckets` didn't say. */
data class AwsBucket(val name: String, val region: String? = null)

/**
 * A bucket's mount folder, beside the SSH hosts' and the containers' (`s3+photos+dev`): the bucket first, as a
 * bucket name has no `+` and a profile name may.
 */
object AwsMounts {
    private const val PREFIX = "s3+"

    data class Target(val profile: String, val bucket: String)

    fun name(profile: String, bucket: String): String = "$PREFIX$bucket+$profile"

    fun parse(name: String): Target? {
        if (!name.startsWith(PREFIX)) return null
        val rest = name.removePrefix(PREFIX)
        val bucket = rest.substringBefore('+').takeIf { it.isNotEmpty() } ?: return null
        val profile = rest.substringAfter('+', "").takeIf { it.isNotEmpty() } ?: return null
        return Target(profile, bucket)
    }

    /** `s3://photos`, as the AWS CLI names a bucket. */
    fun label(bucket: String): String = "s3://$bucket"
}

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
        val signature = hmac(key, toSign).joinToString("") { "%02x".format(it) }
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

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())
}

/** One HTTP request to S3; header names in [S3Response.headers] are lower case. Tests put a fake in its place. */
interface S3Http {
    fun send(method: String, url: String, headers: Map<String, String>): S3Response
}

class S3Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

/** [S3Http] over `HttpURLConnection`. Redirects are not followed: a request signed for one region fails in another. */
object UrlS3Http : S3Http {
    override fun send(method: String, url: String, headers: Map<String, String>): S3Response {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            for ((k, v) in headers) if (!k.equals("host", ignoreCase = true)) c.setRequestProperty(k, v)
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val body = if (method == "HEAD" || stream == null) ByteArray(0) else stream.use { it.readBytes() }
            val h = c.headerFields.entries.mapNotNull { (k, v) -> k?.lowercase()?.let { it to v.joinToString(",") } }.toMap()
            return S3Response(status, h, body)
        } finally {
            c.disconnect()
        }
    }
}

object S3Parse {
    data class Object(val key: String, val size: Long, val mtime: Long)

    /** A page of ListObjectsV2 with `encoding-type=url`: keys and prefixes decoded; [next] the continuation token. */
    data class Page(val prefixes: List<String>, val objects: List<Object>, val next: String?)

    fun listPage(xml: ByteArray): Page {
        val root = document(xml)
        fun decode(s: String) = URLDecoder.decode(s, "UTF-8")
        val prefixes = children(root, "CommonPrefixes").mapNotNull { text(it, "Prefix")?.let(::decode) }
        val objects = children(root, "Contents").mapNotNull { c ->
            val key = text(c, "Key")?.let(::decode) ?: return@mapNotNull null
            Object(key, text(c, "Size")?.toLongOrNull() ?: 0L, text(c, "LastModified")?.let(::isoSeconds) ?: 0L)
        }
        val truncated = text(root, "IsTruncated") == "true"
        return Page(prefixes, objects, if (truncated) text(root, "NextContinuationToken") else null)
    }

    /** S3's error document: `Code`, and `Message` when it has one. */
    fun error(xml: ByteArray): Pair<String, String>? = try {
        val root = document(xml)
        text(root, "Code")?.let { it to text(root, "Message").orEmpty() }
    } catch (e: IOException) {
        null
    }

    /** `s3api list-buckets`: `Buckets[].Name`, with `BucketRegion` when the call had a page size. */
    fun buckets(out: String): List<AwsBucket> =
        Json.list(Json.obj(Json.parse(out))?.get("Buckets")).mapNotNull { v ->
            val o = Json.obj(v) ?: return@mapNotNull null
            val name = Json.str(o["Name"])?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            AwsBucket(name, Json.str(o["BucketRegion"])?.takeIf { it.isNotEmpty() })
        }.sortedBy { it.name }

    /** `Last-Modified` of a HEAD (RFC 1123), in seconds. */
    fun httpSeconds(s: String): Long? = try {
        ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
    } catch (e: DateTimeParseException) {
        null
    }

    private fun isoSeconds(s: String): Long? = try {
        Instant.parse(s).epochSecond
    } catch (e: DateTimeParseException) {
        null
    }

    private fun document(xml: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance()
        // S3's answers have no DTD; one would only be there to make the parser fetch or expand something.
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return try {
            f.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
        } catch (e: org.xml.sax.SAXException) {
            throw IOException("S3's answer is not XML: ${e.message}")
        }
    }

    private fun children(e: Element, tag: String): List<Element> =
        (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }.filter { it.tagName == tag }

    private fun text(e: Element, tag: String): String? = children(e, tag).firstOrNull()?.textContent
}

/**
 * A bucket's objects as read-only [RemoteFiles], for the [SftpServer] sshfs talks to (spec §5.2 item 10): keys split at
 * `/` make the folders, as in the S3 console. Every request is signed with [credentials] (true: fetch them again, the
 * ones given were refused as expired). A folder's listing is kept for [listTtlMs], so the `stat` sshfs sends for each
 * of its entries costs no request. [region] null: asked of S3 on the first request.
 */
class S3Files(
    private val bucket: String,
    private var region: String?,
    private val credentials: (Boolean) -> AwsCredentials,
    private val http: S3Http = UrlS3Http,
    private val clock: () -> Long = System::currentTimeMillis,
    private val listTtlMs: Long = 30_000L,
) : RemoteFiles {
    private val mounted = clock() / 1000
    private val listed = HashMap<String, Pair<Long, Map<String, RemoteFiles.Attrs>>>()

    override fun stat(path: String): RemoteFiles.Attrs {
        val key = key(path)
        if (key.isEmpty()) return dir()
        val parent = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
        val name = key.substringAfterLast('/')
        cached(parent)?.let { return it[name] ?: throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist") }
        val head = request("HEAD", key)
        if (head.status == 200) {
            return file(head.headers["content-length"]?.toLongOrNull() ?: 0L, head.headers["last-modified"]?.let(S3Parse::httpSeconds) ?: mounted)
        }
        if (head.status != 404) fail(head, path)
        // No object by that name: a folder when any key starts with it and a slash.
        val probe = request("GET", null, listOf("list-type" to "2", "prefix" to "$key/", "max-keys" to "1", "encoding-type" to "url"))
        if (probe.status != 200) fail(probe, path)
        val page = S3Parse.listPage(probe.body)
        if (page.objects.isEmpty() && page.prefixes.isEmpty()) throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
        return dir()
    }

    override fun lstat(path: String): RemoteFiles.Attrs = stat(path)

    override fun readlink(path: String): String = throw SftpException(SftpServer.FAILURE, "a bucket has no links")

    override fun list(dir: String): List<RemoteFiles.Entry> {
        val key = key(dir)
        val prefix = if (key.isEmpty()) "" else "$key/"
        val entries = LinkedHashMap<String, RemoteFiles.Attrs>()
        var token: String? = null
        do {
            val query = listOfNotNull("list-type" to "2", "delimiter" to "/", "prefix" to prefix, "encoding-type" to "url", token?.let { "continuation-token" to it })
            val r = request("GET", null, query)
            if (r.status != 200) fail(r, dir)
            val page = S3Parse.listPage(r.body)
            for (p in page.prefixes) p.removePrefix(prefix).trimEnd('/').takeIf { it.isNotEmpty() && '/' !in it }?.let { entries[it] = dir() }
            // The console's "folder" object (the key ending in a slash) is the folder itself, not an entry in it.
            for (o in page.objects) o.key.removePrefix(prefix).takeIf { it.isNotEmpty() && '/' !in it }?.let { entries.putIfAbsent(it, file(o.size, o.mtime)) }
            token = page.next
        } while (token != null)
        if (key.isNotEmpty() && entries.isEmpty()) stat(dir)
        listed[normal(dir)] = clock() to entries
        return entries.map { (n, a) -> RemoteFiles.Entry(n, a) }
    }

    override fun read(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val r = request("GET", key(path), headers = mapOf("range" to "bytes=$offset-${offset + length - 1}"))
        return when (r.status) {
            206 -> r.body
            // No range support on the way: the whole object came.
            200 -> if (offset >= r.body.size) ByteArray(0) else r.body.copyOfRange(offset.toInt(), minOf(r.body.size.toLong(), offset + length).toInt())
            416 -> ByteArray(0)
            else -> fail(r, path)
        }
    }

    override fun write(path: String, data: File) = readOnly()
    override fun remove(path: String) = readOnly()
    override fun mkdir(path: String) = readOnly()
    override fun rmdir(path: String) = readOnly()
    override fun rename(from: String, to: String, overwrite: Boolean) = readOnly()
    override fun truncate(path: String, size: Long) = readOnly()
    override fun chmod(path: String, mode: Int) = readOnly()

    private fun readOnly(): Nothing = throw SftpException(SftpServer.PERMISSION_DENIED, "buckets are read-only here")

    private fun cached(dir: String): Map<String, RemoteFiles.Attrs>? =
        listed[normal(dir)]?.takeIf { clock() - it.first < listTtlMs }?.second

    private fun normal(dir: String) = "/" + key(dir)

    /** The object key of an SFTP path: no leading or trailing slash, `.` and empty segments dropped. */
    private fun key(path: String): String = path.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")

    private fun dir() = RemoteFiles.Attrs(0, DIR_MODE, mounted)

    private fun file(size: Long, mtime: Long) = RemoteFiles.Attrs(size, FILE_MODE, mtime)

    private fun fail(r: S3Response, path: String): Nothing {
        val (code, message) = S3Parse.error(r.body) ?: ("" to "")
        val why = message.ifEmpty { code.ifEmpty { "HTTP ${r.status}" } }
        throw when (r.status) {
            404 -> SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
            403 -> SftpException(SftpServer.PERMISSION_DENIED, "no permission for $path: $why")
            else -> SftpException(SftpServer.FAILURE, "S3 failed on $path: $why")
        }
    }

    /** [key] null for the bucket itself; a request refused for expired credentials is sent once more with new ones. */
    private fun request(method: String, key: String?, query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap()): S3Response {
        val first = send(method, key, query, headers, credentials(false))
        if (first.status != 400 && first.status != 403) return first
        val code = S3Parse.error(first.body)?.first
        // A HEAD has no body to say why: any refusal is tried once more.
        if (method != "HEAD" && code != "ExpiredToken" && code != "TokenRefreshRequired") return first
        return send(method, key, query, headers, credentials(true))
    }

    private fun send(method: String, key: String?, query: List<Pair<String, String>>, headers: Map<String, String>, creds: AwsCredentials): S3Response {
        val r = region ?: findRegion(creds).also { region = it }
        val domain = if (r.startsWith("cn-")) "amazonaws.com.cn" else "amazonaws.com"
        // A bucket name with dots doesn't match the certificate of *.s3.<region>.amazonaws.com: its name goes in the path.
        val pathStyle = '.' in bucket
        val host = if (pathStyle) "s3.$r.$domain" else "$bucket.s3.$r.$domain"
        val path = (if (pathStyle) "/$bucket" else "") + "/" + (key?.let { SigV4.uriEncode(it, slash = false) } ?: "")
        return signed(method, host, path, query, headers, creds, r)
    }

    /** S3 names a bucket's region in `x-amz-bucket-region`, on any answer to a HEAD of it, even a refusal. */
    private fun findRegion(creds: AwsCredentials): String {
        val r = signed("HEAD", "s3.amazonaws.com", "/$bucket", emptyList(), emptyMap(), creds, "us-east-1")
        return r.headers["x-amz-bucket-region"]?.takeIf { it.isNotEmpty() } ?: throw IOException("can't find the region of $bucket (HTTP ${r.status})")
    }

    private fun signed(
        method: String, host: String, path: String, query: List<Pair<String, String>>, extra: Map<String, String>, creds: AwsCredentials, region: String,
    ): S3Response {
        val date = SigV4.amzDate(clock())
        val headers = LinkedHashMap<String, String>()
        headers["host"] = host
        headers["x-amz-date"] = date
        headers["x-amz-content-sha256"] = SigV4.EMPTY_SHA256
        creds.sessionToken?.let { headers["x-amz-security-token"] = it }
        headers.putAll(extra)
        headers["authorization"] = SigV4.authorization(method, path, query, headers, SigV4.EMPTY_SHA256, creds, region, "s3", date)
        val q = query.joinToString("&") { (k, v) -> SigV4.uriEncode(k, slash = true) + "=" + SigV4.uriEncode(v, slash = true) }
        return http.send(method, "https://$host$path" + if (q.isEmpty()) "" else "?$q", headers)
    }

    companion object {
        /** dr-xr-xr-x and r--r--r--: nothing in a bucket can be changed from here. */
        const val DIR_MODE = 0x4000 or 0x16D
        const val FILE_MODE = 0x8000 or 0x124
    }
}
