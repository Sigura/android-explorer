package com.mediaviewer.desktop

import com.mediaviewer.data.aws.AwsSignIn
import com.mediaviewer.data.aws.AwsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AwsProfilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun identity(account: String) = SshRunner.Result(0, """{"UserId": "AIDAEXAMPLE", "Account": "$account", "Arn": "arn:aws:iam::$account:user/me"}""", "")
    private fun regions(vararg names: String) =
        SshRunner.Result(0, """{"Regions": [${names.joinToString(",") { """{"Endpoint": "ec2.$it.amazonaws.com", "RegionName": "$it", "OptInStatus": "opt-in-not-required"}""" }}]}""", "")
    private fun instances(vararg idAndName: Pair<String, String>) = SshRunner.Result(
        0,
        """{"Reservations": [{"Instances": [${idAndName.joinToString(",") { (id, name) ->
            """{"InstanceId": "$id", "PrivateIpAddress": "10.0.0.1", "State": {"Code": 16, "Name": "running"}, "Tags": [{"Key": "Name", "Value": "$name"}]}"""
        }}], "OwnerId": "111111111111"}]}""",
        "",
    )
    private val ssoExpired = SshRunner.Result(
        255, "", "\naws: [ERROR]: The SSO session associated with this profile has expired or is otherwise invalid. To refresh this SSO session run aws sso login with the corresponding profile.\n",
    )

    /** Answers by the words after `aws`, with `--profile` and `--region` values kept: `sts get-caller-identity --profile dev …`. */
    private inner class FakeRunner(var installed: Boolean = true) : AwsRunner {
        val calls: MutableList<List<String>> = Collections.synchronizedList(ArrayList())
        val answers = ConcurrentHashMap<String, SshRunner.Result>()
        /** Called before answering; tests block in it. */
        @Volatile var before: (List<String>) -> Unit = {}
        var started: Started? = null
        /** An exit code `aws` ends with before [watch] returns. */
        @Volatile var endAtOnce: Int? = null

        inner class Started(val args: List<String>, val onLine: (String) -> Unit, val onEnd: (Int) -> Unit) : AutoCloseable {
            @Volatile var closed = false
            override fun close() {
                closed = true
                onEnd(143)
            }
        }

        fun key(verb: String, profile: String? = null, region: String? = null) = listOfNotNull(verb, profile, region).joinToString(" ")

        private fun keyOf(args: List<String>): String {
            val verb = args.takeWhile { !it.startsWith("--") }.joinToString(" ")
            fun value(flag: String) = args.indexOf(flag).takeIf { it >= 0 }?.let { args[it + 1] }
            return key(verb, value("--profile"), value("--region"))
        }

        override fun run(args: List<String>, timeoutMs: Long): SshRunner.Result? {
            calls.add(args)
            before(args)
            return answers[keyOf(args)]
        }

        override fun installed() = installed

        override fun watch(args: List<String>, onLine: (String) -> Unit, onEnd: (Int) -> Unit): AutoCloseable? {
            calls.add(args)
            endAtOnce?.let(onEnd)
            return Started(args, onLine, onEnd).also { started = it }
        }
    }

    private var now = 1_000_000L

    private fun profiles(runner: FakeRunner, cache: File? = File(tmp.root, "aws.tsv")) =
        AwsProfiles(runner, cache, AwsProfiles.Timeouts(local = 2_000, remote = 2_000), clock = { now })

    private fun FakeRunner.staticProfile(name: String, account: String, own: String? = "eu-central-1") {
        answers[key("sts get-caller-identity", name)] = identity(account)
        if (own != null) answers[key("configure get region", name)] = SshRunner.Result(0, "$own\n", "")
        else answers[key("configure get region", name)] = SshRunner.Result(1, "", "")
    }

    @Test
    fun notInstalled() {
        val aws = profiles(FakeRunner(installed = false))
        aws.refresh(false)
        assertEquals(false, aws.accounts.value.installed)
        assertTrue(aws.accounts.value.profiles.isEmpty())
    }

    @Test
    fun instancesOfEveryEnabledRegion() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "dev\n", "")
        r.staticProfile("dev", "111111111111")
        r.answers[r.key("ec2 describe-regions", "dev", "eu-central-1")] = regions("eu-central-1", "us-east-1", "ap-south-1")
        r.answers[r.key("ec2 describe-instances", "dev", "eu-central-1")] = instances("i-1" to "web-1")
        r.answers[r.key("ec2 describe-instances", "dev", "us-east-1")] = instances("i-2" to "api")
        // A region that fails while others answer is left out.
        r.answers[r.key("ec2 describe-instances", "dev", "ap-south-1")] = SshRunner.Result(254, "", "aws: [ERROR]: An error occurred (AuthFailure) when calling the DescribeInstances operation: nope\n")
        val aws = profiles(r)
        aws.refresh(false)
        val p = aws.accounts.value.profiles.single()
        assertEquals("111111111111", p.account)
        assertNull(p.error)
        assertNull(p.instancesError)
        assertEquals(listOf("api (us-east-1)", "web-1 (eu-central-1)"), p.instances.map { it.label })
        // Every call with no way to prompt: the filter for running instances and JSON whatever the profile's output setting.
        val describe = r.calls.first { it.take(2) == listOf("ec2", "describe-instances") }
        assertTrue(describe.containsAll(listOf("--filters", "Name=instance-state-name,Values=running", "--output", "json", "--no-cli-pager")))
    }

    @Test
    fun aProfileWithoutARegionAsksUsEast1ForTheRegions() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "dev\n", "")
        r.staticProfile("dev", "111111111111", own = null)
        r.answers[r.key("ec2 describe-regions", "dev", "us-east-1")] = regions("eu-west-1")
        r.answers[r.key("ec2 describe-instances", "dev", "eu-west-1")] = instances("i-1" to "web-1")
        val aws = profiles(r)
        aws.refresh(false)
        assertEquals(listOf("web-1 (eu-west-1)"), aws.accounts.value.profiles.single().instances.map { it.label })
    }

    @Test
    fun bucketsWithTheirRegions() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "dev\nnobuckets\n", "")
        for (p in listOf("dev", "nobuckets")) {
            r.staticProfile(p, "111111111111")
            r.answers[r.key("ec2 describe-regions", p, "eu-central-1")] = regions()
        }
        r.answers[r.key("s3api list-buckets", "dev")] =
            SshRunner.Result(0, """{"Buckets": [{"Name": "logs", "CreationDate": "2024-01-01T00:00:00+00:00", "BucketRegion": "eu-west-1"}], "Owner": {"ID": "x"}}""", "")
        r.answers[r.key("s3api list-buckets", "nobuckets")] =
            SshRunner.Result(254, "", "\naws: [ERROR]: An error occurred (AccessDenied) when calling the ListBuckets operation: Access Denied\n")
        val aws = profiles(r)
        aws.refresh(false)
        val by = aws.accounts.value.profiles.associateBy { it.name }
        assertEquals(listOf(com.mediaviewer.data.aws.AwsBucket("logs", "eu-west-1")), by["dev"]!!.buckets)
        assertEquals(AwsState.NO_BUCKET_PERMISSION, by["nobuckets"]!!.bucketsError?.state)
        // With a page size, so S3 says each bucket's region.
        assertTrue(r.calls.first { it.take(2) == listOf("s3api", "list-buckets") }.containsAll(listOf("--page-size", "1000")))
        assertEquals(listOf("logs"), profiles(FakeRunner()).accounts.value.profiles.flatMap { p -> p.buckets.map { it.name } })
    }

    @Test
    fun reasonsPerProfile() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "sso\nmfa\ndenied\nslow\n", "")
        r.answers[r.key("sts get-caller-identity", "sso")] = ssoExpired
        r.answers[r.key("sts get-caller-identity", "mfa")] = SshRunner.Result(255, "", "Enter MFA code for arn:aws:iam::111111111111:mfa/me: \naws: [ERROR]: \n")
        r.staticProfile("denied", "333333333333")
        r.answers[r.key("ec2 describe-regions", "denied", "eu-central-1")] =
            SshRunner.Result(254, "", "\naws: [ERROR]: An error occurred (UnauthorizedOperation) when calling the DescribeRegions operation: You are not authorized to perform this operation.\n")
        // "slow": no answer (the fake's null is a timeout).
        val aws = profiles(r)
        aws.refresh(false)
        val by = aws.accounts.value.profiles.associateBy { it.name }
        assertEquals(AwsState.SSO_EXPIRED, by["sso"]!!.error?.state)
        assertEquals(AwsState.NEEDS_MFA, by["mfa"]!!.error?.state)
        assertEquals(AwsState.NO_INSTANCE_PERMISSION, by["denied"]!!.instancesError?.state)
        assertEquals("no answer within 2 s", by["slow"]!!.error?.text)
        assertEquals(listOf("sso"), com.mediaviewer.data.aws.AwsRules.toSignIn(aws.accounts.value))
    }

    @Test
    fun profilesAreCheckedInParallel() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "a\nb\n", "")
        r.answers[r.key("sts get-caller-identity", "a")] = ssoExpired
        r.answers[r.key("sts get-caller-identity", "b")] = ssoExpired
        // Each profile's first call waits for the other's: one after the other would never get past it.
        val both = CountDownLatch(2)
        r.before = { args ->
            if (args[0] == "sts") {
                both.countDown()
                assertTrue("not in parallel", both.await(5, TimeUnit.SECONDS))
            }
        }
        profiles(r).refresh(false)
        assertEquals(0L, both.count)
    }

    @Test
    fun aSignInThatEndsAtOnceCanBeStartedAgain() {
        val r = FakeRunner().apply { endAtOnce = 1 }
        val aws = profiles(r)
        aws.signIn("sso")
        aws.signIn("sso")
        assertEquals(2, r.calls.count { it.take(2) == listOf("sso", "login") })
    }

    @Test
    fun quittingEndsASignIn() {
        val r = FakeRunner()
        val aws = profiles(r)
        aws.signIn("sso")
        aws.close()
        assertTrue(r.started!!.closed)
        assertNull(aws.accounts.value.signIns["sso"])
    }

    @Test
    fun atMostEightAwsAtOnce() {
        val r = FakeRunner()
        val names = (1..3).map { "p$it" }
        val regionNames = (1..10).map { "r$it" }
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, names.joinToString("\n"), "")
        for (n in names) {
            r.staticProfile(n, "11111111111${n.last()}", own = "r1")
            r.answers[r.key("ec2 describe-regions", n, "r1")] = regions(*regionNames.toTypedArray())
            for (g in regionNames) r.answers[r.key("ec2 describe-instances", n, g)] = instances("i-$n$g" to "x")
        }
        val running = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        r.before = {
            most.accumulateAndGet(running.incrementAndGet()) { x, y -> maxOf(x, y) }
            Thread.sleep(20)
            running.decrementAndGet()
        }
        val aws = profiles(r)
        aws.refresh(false)
        assertEquals(30, aws.accounts.value.profiles.sumOf { it.instances.size })
        assertTrue("${most.get()} at once", most.get() in 2..8)
    }

    @Test
    fun atMostEveryFiveMinutesUnlessRefreshed() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "", "")
        val aws = profiles(r)
        aws.refresh(false)
        now += 60_000
        aws.refresh(false)
        assertEquals(1, r.calls.count { it.take(2) == listOf("configure", "list-profiles") })
        aws.refresh(true)
        assertEquals(2, r.calls.count { it.take(2) == listOf("configure", "list-profiles") })
        now += 5 * 60_000
        aws.refresh(false)
        assertEquals(3, r.calls.count { it.take(2) == listOf("configure", "list-profiles") })
        assertEquals("no profiles", com.mediaviewer.data.aws.AwsRules.overall(aws.accounts.value))
    }

    @Test
    fun aCheckShowsFromItsStartToItsEnd() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "", "")
        val aws = profiles(r)
        // Already while the profiles are listed: Settings greys Refresh out.
        val seen = Collections.synchronizedList(ArrayList<Boolean>())
        r.before = { seen.add(aws.accounts.value.checking) }
        aws.refresh(false)
        assertEquals(listOf(true), seen)
        assertEquals(false, aws.accounts.value.checking)
    }

    @Test
    fun theLastResultShowsAtOnceInTheNextRun() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "dev\n", "")
        r.staticProfile("dev", "111111111111")
        r.answers[r.key("ec2 describe-regions", "dev", "eu-central-1")] = regions("eu-central-1")
        r.answers[r.key("ec2 describe-instances", "dev", "eu-central-1")] = instances("i-1" to "web-1")
        profiles(r).refresh(false)
        val cache = File(tmp.root, "aws.tsv")
        assertTrue(cache.isFile)
        // No secrets in it: account, instance ids, names, regions and addresses only.
        val next = profiles(FakeRunner())
        assertEquals(listOf("web-1 (eu-central-1)"), next.accounts.value.profiles.single().instances.map { it.label })
        assertNull(next.accounts.value.installed)
    }

    @Test
    fun withoutANetworkTheLastInstancesAndTheCacheStay() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "dev\nslow\n", "")
        r.staticProfile("dev", "111111111111")
        r.answers[r.key("ec2 describe-regions", "dev", "eu-central-1")] = regions("eu-central-1")
        r.answers[r.key("ec2 describe-instances", "dev", "eu-central-1")] = instances("i-1" to "web-1")
        r.staticProfile("slow", "222222222222")
        r.answers[r.key("ec2 describe-regions", "slow", "eu-central-1")] = regions("eu-central-1")
        r.answers[r.key("ec2 describe-instances", "slow", "eu-central-1")] = instances("i-2" to "api")
        val aws = profiles(r)
        aws.refresh(false)
        r.answers[r.key("sts get-caller-identity", "dev")] =
            SshRunner.Result(255, "", "\naws: [ERROR]: Could not connect to the endpoint URL: \"https://sts.amazonaws.com/\"\n")
        // "slow": no answer at all (the fake's null is a timeout).
        r.answers.remove(r.key("sts get-caller-identity", "slow"))
        aws.refresh(true)
        val by = aws.accounts.value.profiles.associateBy { it.name }
        assertEquals(listOf("web-1 (eu-central-1)"), by["dev"]!!.instances.map { it.label })
        assertEquals(AwsState.NO_NETWORK, by["dev"]!!.notUpdated?.state)
        assertEquals(listOf("api (eu-central-1)"), by["slow"]!!.instances.map { it.label })
        assertEquals(AwsState.NO_ANSWER, by["slow"]!!.notUpdated?.state)
        assertEquals(2, com.mediaviewer.data.aws.AwsRules.withInstances(aws.accounts.value).size)
        // The cache still holds them for the next run.
        assertEquals(listOf("web-1", "api"), profiles(FakeRunner()).accounts.value.profiles.flatMap { p -> p.instances.map { it.name } })
    }

    @Test
    fun signInShowsThePageAndChecksTheProfileAgain() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "sso\n", "")
        r.answers[r.key("sts get-caller-identity", "sso")] = ssoExpired
        val aws = profiles(r)
        aws.refresh(false)
        aws.signIn("sso")
        val s = r.started!!
        assertEquals(listOf("sso", "login", "--profile", "sso"), s.args)
        assertEquals(AwsSignIn(), aws.accounts.value.signIns["sso"])
        for (line in "Attempting to open your default browser.\nIf the browser does not open or you wish to use a different device to authorize this request, open the following URL:\n\nhttps://device.sso.eu-west-1.amazonaws.com/\n\nThen enter the code:\n\nABCD-EFGH".lines()) s.onLine(line)
        assertEquals(AwsSignIn("https://device.sso.eu-west-1.amazonaws.com/", "ABCD-EFGH"), aws.accounts.value.signIns["sso"])
        // Signed in: checked again, and its sections can show.
        r.staticProfile("sso", "444444444444")
        r.answers[r.key("ec2 describe-regions", "sso", "eu-central-1")] = regions("eu-central-1")
        r.answers[r.key("ec2 describe-instances", "sso", "eu-central-1")] = instances("i-9" to "bastion")
        s.onLine("Successfully logged into Start URL: https://my-sso-portal.awsapps.com/start")
        val checked = CountDownLatch(1)
        r.before = { args -> if (args[0] == "sts") checked.await(5, TimeUnit.SECONDS) }
        s.onEnd(0)
        assertEquals(AwsSignIn(signedIn = true), aws.accounts.value.signIns["sso"])
        // A click while it is checked starts no second sign-in.
        aws.signIn("sso")
        assertEquals(1, r.calls.count { it.take(2) == listOf("sso", "login") })
        checked.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (aws.accounts.value.signIns["sso"] != null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertNull(aws.accounts.value.signIns["sso"])
        assertEquals("444444444444", aws.accounts.value.profiles.single().account)
    }

    @Test
    fun aSignInChecksEveryExpiredProfileAgain() {
        val r = FakeRunner()
        r.answers[r.key("configure list-profiles")] = SshRunner.Result(0, "a\nb\n", "")
        r.answers[r.key("sts get-caller-identity", "a")] = ssoExpired
        r.answers[r.key("sts get-caller-identity", "b")] = ssoExpired
        val aws = profiles(r)
        aws.refresh(false)
        aws.signIn("a")
        // Both use the same SSO session: one sign-in is enough for both.
        for (n in listOf("a", "b")) {
            r.staticProfile(n, "555555555555")
            r.answers[r.key("ec2 describe-regions", n, "eu-central-1")] = regions()
        }
        r.started!!.onEnd(0)
        val deadline = System.currentTimeMillis() + 5_000
        while (aws.accounts.value.signIns["a"] != null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(emptyList<String>(), com.mediaviewer.data.aws.AwsRules.toSignIn(aws.accounts.value))
        assertEquals(listOf("555555555555", "555555555555"), aws.accounts.value.profiles.map { it.account })
    }

    @Test
    fun aFailedSignInSaysWhyAndCancelStopsIt() {
        val r = FakeRunner()
        val aws = profiles(r)
        aws.signIn("sso")
        r.started!!.onLine("")
        r.started!!.onLine("aws: [ERROR]: An error occurred (InvalidRequestException) when calling the StartDeviceAuthorization operation: bad start url")
        r.started!!.onEnd(255)
        assertEquals(
            "An error occurred (InvalidRequestException) when calling the StartDeviceAuthorization operation: bad start url",
            aws.accounts.value.signIns["sso"]?.error,
        )
        aws.signIn("sso")
        val second = r.started!!
        aws.cancelSignIn("sso")
        assertTrue(second.closed)
        assertNull(aws.accounts.value.signIns["sso"])
    }
}
