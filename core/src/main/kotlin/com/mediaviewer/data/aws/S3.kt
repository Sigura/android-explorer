package com.mediaviewer.data.aws

import com.mediaviewer.data.Json
import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLDecoder
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64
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
        return md.digest().joinToString("") { "%02x".format(it) }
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

    /** The text of [tag] under the root of an answer (`UploadId`, a copy's `ETag`). */
    fun value(xml: ByteArray, tag: String): String? = text(document(xml), tag)

    /** DeleteObjects in quiet mode lists only the keys it couldn't delete: key and message. */
    fun deleteErrors(xml: ByteArray): List<Pair<String, String>> =
        children(document(xml), "Error").map { e -> text(e, "Key").orEmpty() to (text(e, "Message") ?: text(e, "Code")).orEmpty() }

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
 * A bucket's objects as [RemoteFiles], for the [SftpServer] sshfs talks to (spec §5.2 item 10): keys split at `/` make
 * the folders, as in the S3 console. Every request is signed with [credentials] (true: fetch them again, the ones given
 * were refused as expired). A folder's listing is kept for [listTtlMs], so the `stat` sshfs sends for each of its
 * entries costs no request; changes made here update it. [region] null: asked of S3 on the first request.
 *
 * S3 has no folders and no rename: a folder is the keys under a prefix, kept while empty by the console's marker object
 * (`name/`), and a rename copies each object and deletes the old one. A file above [singlePutMax] goes up in parts of
 * [partSize] or more. The first change S3 refuses (403) makes the bucket read-only until it is mounted again: the modes
 * say so and [onReadOnly] gets S3's reason.
 */
class S3Files(
    private val bucket: String,
    private var region: String?,
    private val credentials: (Boolean) -> AwsCredentials,
    private val http: S3Http = UrlS3Http,
    private val clock: () -> Long = System::currentTimeMillis,
    private val listTtlMs: Long = 30_000L,
    private val onReadOnly: (String) -> Unit = {},
    private val singlePutMax: Long = 64L shl 20,
    private val partSize: Long = 16L shl 20,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : RemoteFiles {
    private val mounted = clock() / 1000
    private val listed = HashMap<String, Pair<Long, MutableMap<String, RemoteFiles.Attrs>>>()

    /** Why S3 refused a change; null while changes are allowed. */
    @Volatile
    var readOnly: String? = null
        private set

    override fun stat(path: String): RemoteFiles.Attrs {
        val key = key(path)
        if (key.isEmpty()) return dir()
        cached(parentOf(key))?.let { return it[key.substringAfterLast('/')] ?: throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist") }
        val head = request("HEAD", key)
        if (head.status == 200) {
            return file(head.headers["content-length"]?.toLongOrNull() ?: 0L, head.headers["last-modified"]?.let(S3Parse::httpSeconds) ?: mounted)
        }
        if (head.status != 404) fail(head, path)
        // No object by that name: a folder when any key starts with it and a slash.
        if (firstUnder(key, path, 1).isEmpty()) throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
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
        listed["/$key"] = clock() to entries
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

    override fun write(path: String, data: File) = change {
        val key = objectKey(path)
        val size = data.length()
        if (size <= singlePutMax) {
            put(key, S3Body(data, 0L, size), path)
        } else {
            multipart(key, size, maxOf(partSize, ceilDiv(size, MAX_PARTS)), path) { n, from, length, upload ->
                val r = request("PUT", key, listOf("partNumber" to "$n", "uploadId" to upload), body = S3Body(data, from, length))
                if (r.status != 200) failChange(r, path)
                r.headers["etag"] ?: throw IOException("S3 gave no ETag for part $n of $path")
            }
        }
        remember(key, file(size, clock() / 1000))
    }

    override fun remove(path: String) = change {
        val key = objectKey(path)
        if (stat(path).isDirectory) throw SftpException(SftpServer.FAILURE, "$path is a folder")
        keepFolderOf(key, path)
        val r = request("DELETE", key)
        if (r.status !in 200..299) failChange(r, path)
        forget(key)
    }

    override fun mkdir(path: String) = change {
        val key = objectKey(path)
        if (exists(path)) throw SftpException(SftpServer.FAILURE, "$path exists")
        put("$key/", S3Body(ByteArray(0)), path)
        remember(key, dir())
    }

    override fun rmdir(path: String) = change {
        val key = objectKey(path)
        val inside = firstUnder(key, path, 2)
        if (inside.isEmpty()) throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
        if (inside.any { it != "$key/" }) throw SftpException(SftpServer.FAILURE, "$path isn't empty")
        keepFolderOf(key, path)
        val r = request("DELETE", "$key/")
        if (r.status !in 200..299) failChange(r, path)
        forget(key)
    }

    override fun rename(from: String, to: String, overwrite: Boolean) = change {
        val source = objectKey(from)
        val target = objectKey(to)
        if (source == target) return@change
        if (target.startsWith("$source/")) throw SftpException(SftpServer.FAILURE, "$from can't go into itself")
        val a = stat(from)
        val there = try {
            stat(to)
        } catch (e: SftpException) {
            if (e.status != SftpServer.NO_SUCH_FILE) throw e
            null
        }
        if (there != null && (a.isDirectory || there.isDirectory || !overwrite)) throw SftpException(SftpServer.FAILURE, "$to exists")
        keepFolderOf(source, from)
        if (a.isDirectory) {
            moveFolder(source, target, from)
        } else {
            copy(source, target, a.size, from)
            val r = request("DELETE", source)
            if (r.status !in 200..299) failChange(r, from)
        }
        forget(source)
        remember(target, if (a.isDirectory) dir() else file(a.size, clock() / 1000))
    }

    /** To 0 bytes, or any size up to [singlePutMax]: the object is sent again, as S3 can't change one in place. */
    override fun truncate(path: String, size: Long) = change {
        val key = objectKey(path)
        if (size > singlePutMax) throw SftpException(SftpServer.FAILURE, "$path: a bucket's file can be cut to ${singlePutMax shr 20} MB at most")
        val now = if (size == 0L) ByteArray(0) else read(path, 0L, size.toInt())
        put(key, S3Body(now.copyOf(size.toInt())), path)
        remember(key, file(size, clock() / 1000))
    }

    /** S3 has no modes; accepted, so `cp -p` and editors that keep a file's mode don't fail. */
    override fun chmod(path: String, mode: Int) = change {}

    private inline fun change(block: () -> Unit) {
        readOnly?.let { throw SftpException(SftpServer.PERMISSION_DENIED, "${AwsMounts.label(bucket)} is read-only: $it") }
        block()
    }

    private fun objectKey(path: String): String = key(path).ifEmpty { throw SftpException(SftpServer.PERMISSION_DENIED, "the bucket itself can't change") }

    private fun exists(path: String): Boolean = try {
        stat(path)
        true
    } catch (e: SftpException) {
        if (e.status != SftpServer.NO_SUCH_FILE) throw e
        false
    }

    /** Up to [max] keys under the folder [key], the marker included. */
    private fun firstUnder(key: String, path: String, max: Int): List<String> {
        val r = request("GET", null, listOf("list-type" to "2", "prefix" to "$key/", "max-keys" to "$max", "encoding-type" to "url"))
        if (r.status != 200) fail(r, path)
        val page = S3Parse.listPage(r.body)
        return page.objects.map { it.key } + page.prefixes
    }

    private fun put(key: String, body: S3Body, path: String) {
        val r = request("PUT", key, headers = contentType(key), body = body)
        if (r.status != 200) failChange(r, path)
    }

    private fun contentType(key: String): Map<String, String> =
        URLConnection.guessContentTypeFromName(key.substringAfterLast('/'))?.let { mapOf("content-type" to it) } ?: emptyMap()

    /**
     * Before the last entry of [key]'s folder goes: without a marker the folder would go with it, and the folder open
     * in the app would vanish. Known from the listing when it is kept; otherwise the marker is written anyway.
     */
    private fun keepFolderOf(key: String, path: String) {
        val folder = key.substringBeforeLast('/', "")
        if (folder.isEmpty()) return
        val name = key.substringAfterLast('/')
        if (cached("/$folder")?.keys?.any { it != name } == true) return
        put("$folder/", S3Body(ByteArray(0)), path)
    }

    /** Page by page, so any number of objects takes the same memory: each page is deleted once all of it was copied. */
    private fun moveFolder(source: String, target: String, path: String) {
        while (true) {
            val r = request("GET", null, listOf("list-type" to "2", "prefix" to "$source/", "encoding-type" to "url"))
            if (r.status != 200) fail(r, path)
            val objects = S3Parse.listPage(r.body).objects
            if (objects.isEmpty()) return
            for (o in objects) copy(o.key, target + o.key.removePrefix(source), o.size, path)
            deleteAll(objects.map { it.key }, path)
        }
    }

    /** CopyObject up to 5 GB; above, the copy goes in parts, as S3 copies no more in one request. */
    private fun copy(source: String, target: String, size: Long, path: String) {
        val from = "/$bucket/" + SigV4.uriEncode(source, slash = false)
        if (size <= COPY_MAX) {
            val r = request("PUT", target, headers = mapOf("x-amz-copy-source" to from), body = S3Body(ByteArray(0)))
            // A copy can fail after S3 answered 200: the error is then the body.
            if (r.status != 200 || S3Parse.error(r.body) != null) failChange(r, path)
            return
        }
        multipart(target, size, maxOf(COPY_PART, ceilDiv(size, MAX_PARTS)), path) { n, at, length, upload ->
            val r = request(
                "PUT", target, listOf("partNumber" to "$n", "uploadId" to upload),
                mapOf("x-amz-copy-source" to from, "x-amz-copy-source-range" to "bytes=$at-${at + length - 1}"), S3Body(ByteArray(0)),
            )
            if (r.status != 200 || S3Parse.error(r.body) != null) failChange(r, path)
            S3Parse.value(r.body, "ETag") ?: throw IOException("S3 gave no ETag for part $n of $path")
        }
    }

    /** DeleteObjects, 1000 keys a request (S3's limit). */
    private fun deleteAll(keys: List<String>, path: String) {
        for (batch in keys.chunked(1000)) {
            val xml = "<Delete><Quiet>true</Quiet>" + batch.joinToString("") { "<Object><Key>${escape(it)}</Key></Object>" } + "</Delete>"
            val body = xml.toByteArray()
            val md5 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(body))
            val r = request("POST", null, listOf("delete" to ""), mapOf("content-md5" to md5, "content-type" to "application/xml"), S3Body(body))
            if (r.status != 200) failChange(r, path)
            S3Parse.deleteErrors(r.body).firstOrNull()?.let { (key, why) -> throw SftpException(SftpServer.FAILURE, "S3 didn't delete $key: $why") }
        }
    }

    /**
     * A multipart upload of [size] bytes in parts of [part] bytes; [send] sends part n (from 1) and returns its ETag.
     * On failure the upload is aborted, so S3 keeps (and bills) no parts.
     */
    private fun multipart(key: String, size: Long, part: Long, path: String, send: (Int, Long, Long, String) -> String) {
        val start = request("POST", key, listOf("uploads" to ""), contentType(key), S3Body(ByteArray(0)))
        if (start.status != 200) failChange(start, path)
        val upload = S3Parse.value(start.body, "UploadId") ?: throw IOException("S3 gave no upload id for $path")
        try {
            val tags = ArrayList<String>()
            var at = 0L
            while (at < size) {
                val length = minOf(part, size - at)
                tags.add(send(tags.size + 1, at, length, upload))
                at += length
            }
            val xml = "<CompleteMultipartUpload>" + tags.withIndex().joinToString("") { (i, t) -> "<Part><PartNumber>${i + 1}</PartNumber><ETag>${escape(t)}</ETag></Part>" } + "</CompleteMultipartUpload>"
            val done = request("POST", key, listOf("uploadId" to upload), mapOf("content-type" to "application/xml"), S3Body(xml.toByteArray()))
            if (done.status != 200 || S3Parse.error(done.body) != null) failChange(done, path)
        } catch (e: IOException) {
            try {
                val r = request("DELETE", key, listOf("uploadId" to upload))
                if (r.status !in 200..299 && r.status != 404) e.addSuppressed(IOException("the parts of $path stay in S3 (upload $upload): HTTP ${r.status}"))
            } catch (abort: IOException) {
                e.addSuppressed(abort)
            }
            throw e
        }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b

    private fun cached(dir: String): MutableMap<String, RemoteFiles.Attrs>? =
        listed[dir]?.takeIf { clock() - it.first < listTtlMs }?.second

    private fun parentOf(key: String) = "/" + key.substringBeforeLast('/', "")

    /** [key] is there now, in its folder's kept listing. */
    private fun remember(key: String, a: RemoteFiles.Attrs) {
        listed[parentOf(key)]?.second?.put(key.substringAfterLast('/'), a)
    }

    /** [key] and anything under it are gone. */
    private fun forget(key: String) {
        listed[parentOf(key)]?.second?.remove(key.substringAfterLast('/'))
        listed.keys.removeAll { it == "/$key" || it.startsWith("/$key/") }
    }

    /** The object key of an SFTP path: no leading or trailing slash, `.` and empty segments dropped. */
    private fun key(path: String): String = path.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")

    private fun dir() = RemoteFiles.Attrs(0, if (readOnly == null) DIR_MODE else READ_ONLY_DIR_MODE, mounted)

    private fun file(size: Long, mtime: Long) = RemoteFiles.Attrs(size, if (readOnly == null) FILE_MODE else READ_ONLY_FILE_MODE, mtime)

    private fun fail(r: S3Response, path: String): Nothing {
        val (code, message) = S3Parse.error(r.body) ?: ("" to "")
        val why = message.ifEmpty { code.ifEmpty { "HTTP ${r.status}" } }
        throw when (r.status) {
            404 -> SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
            403 -> SftpException(SftpServer.PERMISSION_DENIED, "no permission for $path: $why")
            else -> SftpException(SftpServer.FAILURE, "S3 failed on $path: $why")
        }
    }

    /** As [fail]; a refusal (403) makes the bucket read-only, with S3's reason. */
    private fun failChange(r: S3Response, path: String): Nothing {
        if (r.status == 403 && readOnly == null) {
            val (code, message) = S3Parse.error(r.body) ?: ("" to "")
            val why = message.ifEmpty { code.ifEmpty { "HTTP 403" } }
            readOnly = why
            // The kept listings carry the old modes.
            listed.clear()
            onReadOnly(why)
        }
        fail(r, path)
    }

    /**
     * [key] null for the bucket itself. A request refused for expired credentials is sent once more with new ones; one
     * S3 couldn't answer (500, 503 SlowDown) once more after a second.
     */
    private fun request(
        method: String, key: String?, query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap(), body: S3Body? = null,
    ): S3Response {
        var creds = credentials(false)
        var r = send(method, key, query, headers, body, creds)
        if (r.status == 400 || r.status == 403) {
            val code = S3Parse.error(r.body)?.first
            // A HEAD has no body to say why: any refusal is tried once more.
            if (method == "HEAD" || code == "ExpiredToken" || code == "TokenRefreshRequired") {
                creds = credentials(true)
                r = send(method, key, query, headers, body, creds)
            }
        }
        if (r.status == 500 || r.status == 503) {
            sleep(1000L)
            r = send(method, key, query, headers, body, creds)
        }
        return r
    }

    private fun send(method: String, key: String?, query: List<Pair<String, String>>, headers: Map<String, String>, body: S3Body?, creds: AwsCredentials): S3Response {
        val r = region ?: findRegion(creds).also { region = it }
        val domain = if (r.startsWith("cn-")) "amazonaws.com.cn" else "amazonaws.com"
        // A bucket name with dots doesn't match the certificate of *.s3.<region>.amazonaws.com: its name goes in the path.
        val pathStyle = '.' in bucket
        val host = if (pathStyle) "s3.$r.$domain" else "$bucket.s3.$r.$domain"
        val path = (if (pathStyle) "/$bucket" else "") + "/" + (key?.let { SigV4.uriEncode(it, slash = false) } ?: "")
        return signed(method, host, path, query, headers, body, creds, r)
    }

    /** S3 names a bucket's region in `x-amz-bucket-region`, on any answer to a HEAD of it, even a refusal. */
    private fun findRegion(creds: AwsCredentials): String {
        val r = signed("HEAD", "s3.amazonaws.com", "/$bucket", emptyList(), emptyMap(), null, creds, "us-east-1")
        return r.headers["x-amz-bucket-region"]?.takeIf { it.isNotEmpty() } ?: throw IOException("can't find the region of $bucket (HTTP ${r.status})")
    }

    private fun signed(
        method: String, host: String, path: String, query: List<Pair<String, String>>, extra: Map<String, String>, body: S3Body?, creds: AwsCredentials, region: String,
    ): S3Response {
        val date = SigV4.amzDate(clock())
        val hash = body?.sha256() ?: SigV4.EMPTY_SHA256
        val headers = LinkedHashMap<String, String>()
        headers["host"] = host
        headers["x-amz-date"] = date
        headers["x-amz-content-sha256"] = hash
        creds.sessionToken?.let { headers["x-amz-security-token"] = it }
        headers.putAll(extra)
        headers["authorization"] = SigV4.authorization(method, path, query, headers, hash, creds, region, "s3", date)
        val q = query.joinToString("&") { (k, v) -> SigV4.uriEncode(k, slash = true) + "=" + SigV4.uriEncode(v, slash = true) }
        return http.send(method, "https://$host$path" + if (q.isEmpty()) "" else "?$q", headers, body)
    }

    companion object {
        /** rwxr-xr-x and rw-r--r--: the kernel checks them (sshfs `default_permissions`). */
        const val DIR_MODE = 0x4000 or 0x1ED
        const val FILE_MODE = 0x8000 or 0x1A4

        /** r-xr-xr-x and r--r--r--: after S3 refused a change. */
        const val READ_ONLY_DIR_MODE = 0x4000 or 0x16D
        const val READ_ONLY_FILE_MODE = 0x8000 or 0x124

        /** S3's limits: parts per upload, and bytes in one CopyObject. */
        private const val MAX_PARTS = 10_000L
        private const val COPY_MAX = 5L shl 30
        private const val COPY_PART = 512L shl 20
    }
}
