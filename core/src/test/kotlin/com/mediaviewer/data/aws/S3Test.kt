package com.mediaviewer.data.aws

import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.PagedListing
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.mediaviewer.data.sftp.SftpServer
import com.mediaviewer.data.ssh.HostPaths
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class S3Test {
    @get:Rule val tmp = TemporaryFolder()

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
        override fun send(method: String, url: String, headers: Map<String, String>, body: S3Body?): S3Response {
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
    fun readsARange() {
        val data = ByteArray(100) { it.toByte() }
        val http = FakeHttp { _, _, headers ->
            val (from, to) = headers["range"]!!.removePrefix("bytes=").split('-').map { it.toInt() }
            if (from >= data.size) S3Response(416, emptyMap(), ByteArray(0)) else ok(data.copyOfRange(from, minOf(to + 1, data.size)), 206)
        }
        val f = files(http)
        assertArrayEquals(data.copyOfRange(10, 20), f.read("/a.bin", 10, 10))
        assertArrayEquals(data.copyOfRange(95, 100), f.read("/a.bin", 95, 10))
        assertEquals(0, f.read("/a.bin", 200, 10).size)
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

    private fun s3(fake: FakeS3, onReadOnly: (String) -> Unit = {}, sleeps: MutableList<Long> = ArrayList()) =
        S3Files("photos", "eu-west-1", { keys }, fake, { 1_800_000_000_000L }, onReadOnly = onReadOnly, singlePutMax = 10, partSize = 4, sleep = { sleeps.add(it) })

    private fun bigFolder(): FakeS3 = FakeS3(pageSize = 100).also { fake ->
        for (i in 0 until 2_500) fake.objects["big/f%05d.jpg".format(i)] = ByteArray(1)
        fake.objects["big/sub/x.jpg"] = ByteArray(1)
        fake.objects["big/.hidden"] = ByteArray(1)
    }

    @Test
    fun aBigFolderIsListedAPageAtATimeUpToTheLimitAndThenTheNextPart() = runBlocking {
        val fake = bigFolder()
        val f = s3(fake)
        val first = PagedListing.scan("/mnt/s3+photos+dev/big", "/big", f, showHidden = false, limit = 1_000).toList()
        val batches = first.filterIsInstance<FolderScanner.Event.Batch>()
        // Ten pages of 100: .hidden, sorted first, counts towards the 1,000 but isn't shown.
        assertEquals(10, batches.size)
        assertEquals(999, batches.sumOf { it.entries.size })
        val e = batches.first().entries.first()
        assertEquals("/mnt/s3+photos+dev/big/f00000.jpg", e.path)
        assertEquals(MediaType.IMAGE, e.type)
        val second = (first.last() as FolderScanner.Event.Capped).rest.toList()
        assertTrue(second.last() is FolderScanner.Event.Capped)
        val third = (second.last() as FolderScanner.Event.Capped).rest.toList()
        assertTrue(third.none { it is FolderScanner.Event.Capped })
        val names = (first + second + third).filterIsInstance<FolderScanner.Event.Batch>().flatMap { b -> b.entries.map { it.name } }
        // 2,500 files and the folder sub; .hidden is left out.
        assertEquals(2_501, names.size)
        assertTrue("sub" in names)
        // Types from the names only: nothing was read, nor asked for one by one.
        assertTrue(fake.sent.all { it.startsWith("GET /?") })
        val before = fake.sent.size
        assertEquals(1L, f.stat("/big/f01234.jpg").size)
        assertEquals(before, fake.sent.size)
    }

    @Test
    fun aListingStopsAtItsLimitAndLoadMoreGoesOn() = runBlocking {
        val f = s3(bigFolder())
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val listing = FolderListing(
                "/mnt/b/big", scope, compareBy<com.mediaviewer.domain.model.FileEntry> { it.name }, showHidden = false,
                scanner = { dir, hidden -> PagedListing.scan(dir, "/big", f, hidden, limit = 1_000) },
                onFailed = { _, why -> fail(why) },
            )
            suspend fun next(): FolderListing.Status = withTimeout(10_000) { listing.status.first { it != FolderListing.Status.LOADING } }
            listing.start()
            assertEquals(FolderListing.Status.CAPPED, next())
            assertEquals(999, listing.snapshot().size)
            listing.start()
            assertEquals(FolderListing.Status.CAPPED, next())
            assertEquals(1_999, listing.snapshot().size)
            listing.start()
            assertEquals(FolderListing.Status.DONE, next())
            assertEquals(2_501, listing.snapshot().size)
        } finally {
            scope.cancel()
        }
    }

    private fun local(bytes: ByteArray): File = tmp.newFile().also { it.writeBytes(bytes) }

    private fun assertFails(status: Int, block: () -> Unit) {
        try {
            block()
            fail()
        } catch (e: SftpException) {
            assertEquals(e.message, status, e.status)
        }
    }

    @Test
    fun smallFilesInOnePutLargeOnesInParts() {
        val fake = FakeS3()
        val f = s3(fake)
        f.write("/2026/a.jpg", local(ByteArray(10) { it.toByte() }))
        assertArrayEquals(ByteArray(10) { it.toByte() }, fake.objects["2026/a.jpg"])
        assertEquals("image/jpeg", fake.types["2026/a.jpg"])
        assertEquals(listOf("PUT /2026/a.jpg"), fake.sent)
        val big = ByteArray(11) { (it * 3).toByte() }
        f.write("/big.bin", local(big))
        assertArrayEquals(big, fake.objects["big.bin"])
        // Parts of 4, 4 and 3 bytes, then the list of them.
        assertEquals(listOf("POST /big.bin?uploads", "PUT /big.bin?partNumber&uploadId", "PUT /big.bin?partNumber&uploadId", "PUT /big.bin?partNumber&uploadId", "POST /big.bin?uploadId"), fake.sent.drop(1))
        assertTrue(fake.uploads.isEmpty())
    }

    @Test
    fun aFailedPartEndsTheUpload() {
        val fake = FakeS3().apply { failPart = 2 }
        val sleeps = ArrayList<Long>()
        assertFails(SftpServer.FAILURE) { s3(fake, sleeps = sleeps).write("/big.bin", local(ByteArray(11))) }
        // Tried once more after a second, then aborted: S3 keeps no parts.
        assertEquals(listOf(1000L), sleeps)
        assertEquals("DELETE /big.bin?uploadId", fake.sent.last())
        assertTrue(fake.uploads.isEmpty())
        assertNull(fake.objects["big.bin"])
    }

    @Test
    fun foldersAreMarkers() {
        val fake = FakeS3()
        val f = s3(fake)
        f.mkdir("/new")
        assertArrayEquals(ByteArray(0), fake.objects["new/"])
        assertTrue(f.list("/").single { it.name == "new" }.attrs.isDirectory)
        assertFails(SftpServer.FAILURE) { f.mkdir("/new") }
        f.write("/new/a.txt", local("hi".toByteArray()))
        assertEquals(listOf("a.txt"), f.list("/new").map { it.name })
        assertFails(SftpServer.FAILURE) { f.rmdir("/new") }
        f.remove("/new/a.txt")
        assertEquals(emptyList<String>(), f.list("/new").map { it.name })
        f.rmdir("/new")
        assertTrue(fake.objects.isEmpty())
        assertFails(SftpServer.NO_SUCH_FILE) { f.stat("/new") }
        assertFails(SftpServer.NO_SUCH_FILE) { f.rmdir("/new") }
        assertFails(SftpServer.NO_SUCH_FILE) { f.remove("/gone.txt") }
    }

    @Test
    fun theLastFileGoesAndItsFolderStays() {
        val fake = FakeS3()
        fake.objects["2026/a.jpg"] = ByteArray(3)
        fake.objects["x/a"] = ByteArray(1)
        fake.objects["x/b"] = ByteArray(1)
        val f = s3(fake)
        f.list("/2026")
        f.remove("/2026/a.jpg")
        // Without its marker the folder open in the app would vanish with its last key.
        assertEquals(setOf("2026/", "x/a", "x/b"), fake.objects.keys)
        assertTrue(f.stat("/2026").isDirectory)
        f.list("/x")
        fake.sent.clear()
        f.remove("/x/a")
        // Another file keeps the folder, as the kept listing says: no marker.
        assertEquals(listOf("DELETE /x/a"), fake.sent)
        assertFails(SftpServer.NO_SUCH_FILE) { f.stat("/x/a") }
    }

    @Test
    fun renameCopiesAndDeletes() {
        val fake = FakeS3(pageSize = 2)
        fake.objects["a.txt"] = "a".toByteArray()
        fake.objects["b.txt"] = "b".toByteArray()
        val f = s3(fake)
        assertFails(SftpServer.FAILURE) { f.rename("/a.txt", "/b.txt", overwrite = false) }
        f.rename("/a.txt", "/c d.txt", overwrite = false)
        assertEquals(setOf("b.txt", "c d.txt"), fake.objects.keys)
        f.rename("/c d.txt", "/b.txt", overwrite = true)
        assertArrayEquals("a".toByteArray(), fake.objects["b.txt"])
        // A folder of more objects than a page: every page is copied, then deleted.
        val old = listOf("trip/", "trip/1.jpg", "trip/2.jpg", "trip/day 2/3.jpg", "trip/day 2/4.jpg")
        old.forEach { fake.objects[it] = it.toByteArray() }
        assertFails(SftpServer.FAILURE) { f.rename("/trip", "/trip/inner", overwrite = false) }
        f.rename("/trip", "/2026/trip", overwrite = false)
        assertEquals(setOf("2026/trip/", "2026/trip/1.jpg", "2026/trip/2.jpg", "2026/trip/day 2/3.jpg", "2026/trip/day 2/4.jpg", "b.txt"), fake.objects.keys)
        assertArrayEquals("trip/day 2/3.jpg".toByteArray(), fake.objects["2026/trip/day 2/3.jpg"])
        assertEquals(3, fake.sent.count { it == "POST /?delete" })
        assertTrue(f.list("/2026").single().attrs.isDirectory)
    }

    @Test
    fun aRefusedChangeMakesTheBucketReadOnly() {
        val fake = FakeS3()
        fake.objects["a.txt"] = "a".toByteArray()
        fake.deny = { method, _, _ -> method == "PUT" }
        val said = ArrayList<String>()
        val f = s3(fake, onReadOnly = { said.add(it) })
        assertEquals(S3Files.FILE_MODE, f.stat("/a.txt").mode)
        assertFails(SftpServer.PERMISSION_DENIED) { f.write("/b.txt", local("b".toByteArray())) }
        assertEquals(listOf("Access Denied"), said)
        assertEquals("Access Denied", f.readOnly)
        assertEquals(S3Files.READ_ONLY_FILE_MODE, f.stat("/a.txt").mode)
        assertEquals(S3Files.READ_ONLY_DIR_MODE, f.stat("/").mode)
        // Refused here, without asking S3 again.
        fake.sent.clear()
        assertFails(SftpServer.PERMISSION_DENIED) { f.remove("/a.txt") }
        assertEquals(emptyList<String>(), fake.sent)
        assertEquals(listOf("Access Denied"), said)
    }

    @Test
    fun truncateAndChmod() {
        val fake = FakeS3()
        fake.objects["a.txt"] = "hello".toByteArray()
        val f = s3(fake)
        f.truncate("/a.txt", 2)
        assertArrayEquals("he".toByteArray(), fake.objects["a.txt"])
        f.truncate("/a.txt", 0)
        assertArrayEquals(ByteArray(0), fake.objects["a.txt"])
        assertFails(SftpServer.FAILURE) { f.truncate("/a.txt", 11) }
        f.chmod("/a.txt", 0x1ED)
    }

    @Test
    fun sshfsWritesAFileThroughTheServer() {
        val fake = FakeS3()
        val server = SftpServer(s3(fake), tmp.newFolder())
        var id = 0
        fun packet(type: Int, body: DataOutputStream.() -> Unit): DataInputStream {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply {
                writeByte(type)
                writeInt(++id)
                body()
            }
            return DataInputStream(ByteArrayInputStream(server.answer(b.toByteArray()))).apply { skipBytes(4 + 1 + 4) }
        }
        fun DataOutputStream.str(s: String) = s.toByteArray().let { writeInt(it.size); write(it) }
        fun DataInputStream.str() = String(ByteArray(readInt()).also { readFully(it) })
        val handle = packet(SftpServer.OPEN) { str("/up/new.txt"); writeInt(SftpServer.FXF_WRITE or SftpServer.FXF_CREAT or SftpServer.FXF_TRUNC); writeInt(0) }.str()
        assertEquals(SftpServer.OK, packet(SftpServer.WRITE) { str(handle); writeLong(0); "hello".toByteArray().let { writeInt(it.size); write(it) } }.readInt())
        assertNull(fake.objects["up/new.txt"])
        assertEquals(SftpServer.OK, packet(SftpServer.CLOSE) { str(handle) }.readInt())
        assertArrayEquals("hello".toByteArray(), fake.objects["up/new.txt"])
    }
}
