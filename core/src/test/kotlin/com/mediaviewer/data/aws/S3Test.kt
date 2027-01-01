package com.mediaviewer.data.aws

import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import com.mediaviewer.data.ssh.HostPaths
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class S3Test {
    // botocore's copy of the AWS SigV4 test suite (tests/unit/auth/aws4_testsuite, test_sigv4.py): its keys, date, region and service.
    private val suite = AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", null, null)
    private val date = "20150830T123600Z"

    private fun suiteAuth(path: String, query: List<Pair<String, String>> = emptyList(), extra: Map<String, String> = emptyMap()) =
        SigV4.authorization("GET", path, query, mapOf("Host" to "example.amazonaws.com", "X-Amz-Date" to date) + extra, SigV4.EMPTY_SHA256, suite, "us-east-1", "service", date)

    @Test
    fun signaturesOfTheAwsTestSuite() {
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31",
            suiteAuth("/"),
        )
        // get-vanilla-query-order-key-case: parameters sorted by name.
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, Signature=b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500",
            suiteAuth("/", listOf("Param2" to "value2", "Param1" to "value1")),
        )
        // get-unreserved: the characters a path keeps as they are.
        val unreserved = "/-._~0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        assertEquals(unreserved, "/" + SigV4.uriEncode(unreserved.drop(1), slash = false))
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, Signature=07ef7494c76fa4850883e2b006601f940f8a34d404d0cfa977f52a65bbf5f24f",
            suiteAuth(unreserved),
        )
        // get-vanilla-with-session-token: the token is a signed header.
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date;x-amz-security-token, Signature=07ec1639c89043aa0e3e2de82b96708f198cceab042d4a97044c66dd9f74e7f8",
            suiteAuth("/", extra = mapOf("X-Amz-Security-Token" to "6e86291e8372ff2a2260956d9b8aae1d763fbf315fa00fa31553b73ebf194267")),
        )
        assertEquals(date, SigV4.amzDate(1440938160_000L))
        assertEquals("a%20b%2Fc%C3%A9", SigV4.uriEncode("a b/cé", slash = true))
        assertEquals("a%20b/c", SigV4.uriEncode("a b/c", slash = false))
    }

    // The shape of ListObjectsV2 with encoding-type=url (botocore's S3 model): keys and prefixes URL-encoded, spaces as +.
    private fun page(prefix: String, objects: List<Pair<String, Long>>, prefixes: List<String>, next: String? = null) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
          <Name>photos</Name><Prefix>${enc(prefix)}</Prefix><KeyCount>${objects.size + prefixes.size}</KeyCount><MaxKeys>1000</MaxKeys>
          <EncodingType>url</EncodingType><IsTruncated>${next != null}</IsTruncated>${next?.let { "<NextContinuationToken>$it</NextContinuationToken>" } ?: ""}
          ${objects.joinToString("") { (k, size) -> "<Contents><Key>${enc(k)}</Key><LastModified>2026-12-01T10:00:00.000Z</LastModified><ETag>&quot;x&quot;</ETag><Size>$size</Size><StorageClass>STANDARD</StorageClass></Contents>" }}
          ${prefixes.joinToString("") { "<CommonPrefixes><Prefix>${enc(it)}</Prefix></CommonPrefixes>" }}
        </ListBucketResult>
    """.trimIndent().toByteArray()

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    @Test
    fun listPagesAndErrors() {
        val p = S3Parse.listPage(page("2026/", listOf("2026/" to 0L, "2026/a b+c.jpg" to 1234L), listOf("2026/july/"), next = "tok=="))
        assertEquals(listOf("2026/july/"), p.prefixes)
        assertEquals(listOf(S3Parse.Object("2026/", 0, 1796119200), S3Parse.Object("2026/a b+c.jpg", 1234, 1796119200)), p.objects)
        assertEquals("tok==", p.next)
        assertNull(S3Parse.listPage(page("", emptyList(), emptyList())).next)
        val err = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>AccessDenied</Code><Message>Access Denied</Message><RequestId>1</RequestId></Error>"
        assertEquals("AccessDenied" to "Access Denied", S3Parse.error(err.toByteArray()))
        assertNull(S3Parse.error(ByteArray(0)))
        // A DTD is refused: it could only be there to make the parser read something.
        val dtd = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><Error><Code>&e;</Code></Error>"
        assertNull(S3Parse.error(dtd.toByteArray()))
        assertEquals(1733046600L, S3Parse.httpSeconds("Sun, 01 Dec 2024 09:50:00 GMT"))
    }

    @Test
    fun bucketsOfTheCli() {
        val out = """{"Buckets": [{"Name": "logs", "CreationDate": "2024-01-01T00:00:00+00:00", "BucketRegion": "eu-west-1"}, {"Name": "archive", "CreationDate": "2024-01-01T00:00:00+00:00"}], "Owner": {"ID": "x"}}"""
        assertEquals(listOf(AwsBucket("archive"), AwsBucket("logs", "eu-west-1")), S3Parse.buckets(out))
        assertEquals(emptyList<AwsBucket>(), S3Parse.buckets("{}"))
        assertTrue(AwsCommands.buckets("dev").containsAll(listOf("s3api", "list-buckets", "--profile", "dev", "--page-size", "1000", "--output", "json")))
    }

    @Test
    fun mountNamesAndPaths() {
        assertEquals("s3+photos+dev", AwsMounts.name("dev", "photos"))
        assertEquals(AwsMounts.Target("my+profile", "photos"), AwsMounts.parse("s3+photos+my+profile"))
        assertNull(AwsMounts.parse("s3+photos"))
        assertNull(AwsMounts.parse("docker+web"))
        val root = "/run/user/1000/media-viewer"
        assertEquals("s3://photos/2026", HostPaths.display("$root/s3+photos+dev/2026", "s3+photos+dev", "$root/s3+photos+dev"))
        assertEquals("s3://photos/", HostPaths.display("$root/s3+photos+dev", "s3+photos+dev", "$root/s3+photos+dev"))
        assertEquals("$root/s3+photos+dev/2026", HostPaths.local("s3://photos/2026", mapOf("s3+photos+dev" to "$root/s3+photos+dev")))
        assertEquals("s3://photos", HostPaths.label("s3+photos+dev"))
        assertEquals("s3://photos", com.mediaviewer.data.docker.DockerMounts.label("s3+photos+dev"))
    }

    /** Answers by [answer]; every request is kept. */
    private class FakeHttp(val answer: (method: String, url: String, headers: Map<String, String>) -> S3Response) : S3Http {
        val sent = ArrayList<Triple<String, String, Map<String, String>>>()
        override fun send(method: String, url: String, headers: Map<String, String>): S3Response {
            sent.add(Triple(method, url, headers))
            return answer(method, url, headers)
        }
    }

    private fun ok(body: ByteArray, status: Int = 200, headers: Map<String, String> = emptyMap()) = S3Response(status, headers, body)
    private val notFound = S3Response(404, emptyMap(), ByteArray(0))
    private val keys = AwsCredentials("AKIDEXAMPLE", "secret", "token", null)

    private fun files(http: S3Http, region: String? = "eu-west-1", creds: (Boolean) -> AwsCredentials = { keys }, now: () -> Long = { 1_800_000_000_000L }) =
        S3Files("photos", region, creds, http, now)

    @Test
    fun foldersFromKeysAndStatFromTheListing() {
        val http = FakeHttp { method, url, _ ->
            when {
                method == "GET" && "prefix=&" in url -> ok(page("", listOf("top.txt" to 5L), listOf("2026/")))
                method == "GET" && "prefix=2026%2F&" in url && "continuation-token" !in url -> ok(page("2026/", listOf("2026/" to 0L, "2026/a.jpg" to 10L), emptyList(), next = "t1"))
                method == "GET" && "continuation-token=t1" in url -> ok(page("2026/", listOf("2026/b.jpg" to 20L), listOf("2026/july/")))
                else -> notFound
            }
        }
        val f = files(http)
        assertEquals(listOf("2026", "top.txt"), f.list("/").map { it.name }.sorted())
        val july = f.list("/2026")
        // Every page, and the folder's own "2026/" object left out.
        assertEquals(listOf("a.jpg", "b.jpg", "july"), july.map { it.name }.sorted())
        assertTrue(july.first { it.name == "july" }.attrs.isDirectory)
        assertEquals(20L, july.first { it.name == "b.jpg" }.attrs.size)
        val before = http.sent.size
        // sshfs stats each entry it listed: answered from the listing, without a request.
        assertEquals(10L, f.stat("/2026/a.jpg").size)
        assertTrue(f.stat("/2026/july").isDirectory)
        try {
            f.stat("/2026/.hidden")
            fail()
        } catch (e: SftpException) {
            assertEquals(SftpServer.NO_SUCH_FILE, e.status)
        }
        assertEquals(before, http.sent.size)
        // Signed for S3 in the bucket's region, with the session token; virtual-hosted, the query encoded as signed.
        val (_, url, headers) = http.sent.first()
        assertEquals("https://photos.s3.eu-west-1.amazonaws.com/?list-type=2&delimiter=%2F&prefix=&encoding-type=url", url)
        assertEquals("token", headers["x-amz-security-token"])
        assertEquals(SigV4.EMPTY_SHA256, headers["x-amz-content-sha256"])
        assertTrue(headers["authorization"]!!.contains("/eu-west-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token,"))
    }

    @Test
    fun statWithoutAListing() {
        val http = FakeHttp { method, url, _ ->
            when {
                method == "HEAD" && url.endsWith("/2026/a%20b.jpg") -> ok(ByteArray(0), headers = mapOf("content-length" to "42", "last-modified" to "Sun, 01 Dec 2024 09:50:00 GMT"))
                method == "GET" && "prefix=2026%2F&max-keys=1" in url -> ok(page("2026/", listOf("2026/x" to 1L), emptyList()))
                method == "GET" && "max-keys=1" in url -> ok(page("", emptyList(), emptyList()))
                else -> notFound
            }
        }
        val f = files(http)
        assertEquals(RemoteFilesAttrs(42, S3Files.FILE_MODE, 1733046600), f.stat("/2026/a b.jpg").let { RemoteFilesAttrs(it.size, it.mode, it.mtime) })
        assertTrue(f.stat("/2026").isDirectory)
        try {
            f.stat("/gone")
            fail()
        } catch (e: SftpException) {
            assertEquals(SftpServer.NO_SUCH_FILE, e.status)
        }
        assertTrue(f.stat("/").isDirectory)
    }

    private data class RemoteFilesAttrs(val size: Long, val mode: Int, val mtime: Long)

    @Test
    fun readsARangeAndChangesNothing() {
        val data = ByteArray(100) { it.toByte() }
        val http = FakeHttp { _, _, headers ->
            val (from, to) = headers["range"]!!.removePrefix("bytes=").split('-').map { it.toInt() }
            if (from >= data.size) S3Response(416, emptyMap(), ByteArray(0)) else ok(data.copyOfRange(from, minOf(to + 1, data.size)), 206)
        }
        val f = files(http)
        assertArrayEquals(data.copyOfRange(10, 20), f.read("/a.bin", 10, 10))
        assertArrayEquals(data.copyOfRange(95, 100), f.read("/a.bin", 95, 10))
        assertEquals(0, f.read("/a.bin", 200, 10).size)
        for (change in listOf<() -> Unit>({ f.remove("/a.bin") }, { f.mkdir("/new") }, { f.write("/a.bin", File("x")) }, { f.rename("/a.bin", "/b.bin", false) })) {
            try {
                change()
                fail()
            } catch (e: SftpException) {
                assertEquals(SftpServer.PERMISSION_DENIED, e.status)
            }
        }
    }

    @Test
    fun aBucketWithDotsAndNoKnownRegion() {
        val http = FakeHttp { method, url, _ ->
            when {
                // S3 names the region even when it refuses.
                method == "HEAD" && url == "https://s3.amazonaws.com/my.photos" -> S3Response(403, mapOf("x-amz-bucket-region" to "eu-central-1"), ByteArray(0))
                else -> ok(page("", emptyList(), emptyList()))
            }
        }
        S3Files("my.photos", null, { keys }, http, { 1_800_000_000_000L }).list("/")
        // Path style: a name with dots doesn't match the certificate of *.s3.<region>.amazonaws.com.
        assertTrue(http.sent.last().second.startsWith("https://s3.eu-central-1.amazonaws.com/my.photos/?"))
        assertTrue(http.sent.first().third["authorization"]!!.contains("/us-east-1/s3/aws4_request"))
    }

    @Test
    fun expiredCredentialsAreFetchedAgainOnce() {
        var fresh = 0
        val http = FakeHttp { _, _, headers ->
            if (headers["x-amz-security-token"] == "old") {
                S3Response(400, emptyMap(), "<Error><Code>ExpiredToken</Code><Message>The provided token has expired.</Message></Error>".toByteArray())
            } else {
                ok(page("", listOf("a" to 1L), emptyList()))
            }
        }
        val f = files(http, creds = { again -> if (again) AwsCredentials("K", "S", "new", null).also { fresh++ } else AwsCredentials("K", "S", "old", null) })
        assertEquals(listOf("a"), f.list("/").map { it.name })
        assertEquals(1, fresh)
        // Refused for another reason: said as it is, not tried again.
        val denied = FakeHttp { _, _, _ -> S3Response(403, emptyMap(), "<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>".toByteArray()) }
        try {
            files(denied).list("/")
            fail()
        } catch (e: SftpException) {
            assertEquals(SftpServer.PERMISSION_DENIED, e.status)
            assertEquals("no permission for /: Access Denied", e.message)
        }
        assertEquals(1, denied.sent.size)
    }

    @Test
    fun profilesKeepTheirBuckets() {
        val p = AwsProfile("dev", "111111111111", buckets = listOf(AwsBucket("logs", "eu-west-1"), AwsBucket("archive")))
        assertEquals(listOf(p), AwsCache.read(AwsCache.write(listOf(p))))
        assertEquals("account 111111111111; 0 running instances; 2 buckets", AwsRules.text(p))
        assertEquals("account 111111111111; 0 running instances; no permission to list buckets", AwsRules.text(p.copy(buckets = emptyList(), bucketsError = AwsError(AwsState.NO_BUCKET_PERMISSION))))
        assertEquals(listOf("dev"), AwsRules.withBuckets(AwsAccounts(profiles = listOf(p, AwsProfile("empty", "2")))).map { it.name })
        // Offline for the buckets only: the last ones stay, marked.
        val kept = AwsRules.merge(p, AwsProfile("dev", "111111111111", bucketsError = AwsError(AwsState.NO_NETWORK)))
        assertEquals(p.buckets, kept.buckets)
        assertEquals(AwsState.NO_NETWORK, kept.notUpdated?.state)
    }
}
