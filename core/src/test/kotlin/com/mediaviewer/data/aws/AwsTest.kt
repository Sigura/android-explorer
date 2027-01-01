package com.mediaviewer.data.aws

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AwsTest {
    // The shape of awscli/examples/ec2/describe-instances.rst (AWS CLI v2 source), shortened; a second, stopped instance without tags.
    private val instances = """
        {
            "Reservations": [
                {
                    "Groups": [],
                    "Instances": [
                        {
                            "AmiLaunchIndex": 0,
                            "InstanceId": "i-1234567890abcdef0",
                            "InstanceType": "t3.nano",
                            "LaunchTime": "2022-11-15T10:48:59+00:00",
                            "Monitoring": {"State": "disabled"},
                            "Placement": {"AvailabilityZone": "us-west-2a", "GroupName": "", "Tenancy": "default"},
                            "PrivateDnsName": "ip-10-0-0-157.us-west-2.compute.internal",
                            "PrivateIpAddress": "10.0.0.157",
                            "ProductCodes": [],
                            "PublicDnsName": "ec2-34-253-223-13.us-west-2.compute.amazonaws.com",
                            "PublicIpAddress": "34.253.223.13",
                            "State": {"Code": 16, "Name": "running"},
                            "EbsOptimized": true,
                            "Tags": [{"Key": "Env", "Value": "prod"}, {"Key": "Name", "Value": "web-1"}]
                        },
                        {
                            "InstanceId": "i-0fedcba9876543210",
                            "PrivateIpAddress": "10.0.0.158",
                            "PublicDnsName": "",
                            "State": {"Code": 80, "Name": "stopped"}
                        }
                    ],
                    "OwnerId": "123456789012",
                    "ReservationId": "r-1234567890abcdef0"
                },
                {
                    "Instances": [{"InstanceId": "i-0aaaabbbbccccdddd", "PrivateIpAddress": "10.0.1.5", "PublicDnsName": "", "State": {"Code": 16, "Name": "running"}}],
                    "OwnerId": "123456789012"
                }
            ]
        }
    """.trimIndent()

    @Test
    fun profiles() {
        assertEquals(listOf("default", "dev", "prod-sso"), AwsParse.profiles("default\ndev\n\nprod-sso\n"))
        assertEquals(emptyList<String>(), AwsParse.profiles(""))
    }

    @Test
    fun identity() {
        // awscli/examples/sts/get-caller-identity.rst.
        assertEquals("123456789012", AwsParse.account("""{"UserId": "AIDASAMPLEUSERID", "Account": "123456789012", "Arn": "arn:aws:iam::123456789012:user/DevAdmin"}"""))
        assertNull(AwsParse.account("not json"))
    }

    @Test
    fun regions() {
        // awscli/examples/ec2/describe-regions.rst, shortened.
        val out = """{"Regions": [{"Endpoint": "ec2.eu-north-1.amazonaws.com", "RegionName": "eu-north-1", "OptInStatus": "opt-in-not-required"},
            {"Endpoint": "ec2.ap-south-1.amazonaws.com", "RegionName": "ap-south-1", "OptInStatus": "opt-in-not-required"}]}"""
        assertEquals(listOf("ap-south-1", "eu-north-1"), AwsParse.regions(out))
        assertEquals("eu-central-1", AwsParse.region("eu-central-1\n"))
        assertNull(AwsParse.region("\n"))
    }

    @Test
    fun runningInstancesWithTheirNames() {
        val list = AwsParse.instances(instances, "us-west-2")
        assertEquals(listOf("web-1", "i-0aaaabbbbccccdddd"), list.map { it.name })
        assertEquals(
            AwsInstance(
                "i-1234567890abcdef0", "web-1", "us-west-2", "34.253.223.13", "10.0.0.157",
                "ec2-34-253-223-13.us-west-2.compute.amazonaws.com", "ip-10-0-0-157.us-west-2.compute.internal",
            ),
            list[0],
        )
        assertEquals("web-1 (us-west-2)", list[0].label)
        // An empty PublicDnsName is no address.
        assertNull(list[1].publicDns)
        assertEquals(emptyList<AwsInstance>(), AwsParse.instances("""{"Reservations": []}""", "eu-west-1"))
    }

    @Test
    fun credentials() {
        // CredentialProcessFormatter in awscli/customizations/configure/exportcreds.py: json.dumps with indent 2; made-up values.
        val c = AwsParse.credentials(
            """
            {
              "Version": 1,
              "AccessKeyId": "AKIDEXAMPLE",
              "SecretAccessKey": "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
              "SessionToken": "token",
              "Expiration": "2027-01-01T12:00:00+00:00"
            }
            """.trimIndent(),
        )!!
        assertEquals("AKIDEXAMPLE", c.accessKeyId)
        assertEquals("token", c.sessionToken)
        assertEquals(1798804800000L, c.expiresAt)
        // Never in a log or a message.
        assertFalse("AKIDEXAMPLE" in c.toString() || "wJalr" in c.toString() || "token" in c.toString())
        // Long-term keys: no token, no expiry.
        val keys = AwsParse.credentials("""{"Version": 1, "AccessKeyId": "AKIDEXAMPLE", "SecretAccessKey": "secret"}""")!!
        assertNull(keys.sessionToken)
        assertNull(keys.expiresAt)
        assertEquals(1798804800500L, AwsParse.credentials("""{"AccessKeyId": "a", "SecretAccessKey": "b", "Expiration": "2027-01-01T14:00:00.5+02:00"}""")!!.expiresAt)
        assertNull(AwsParse.credentials("""{"Version": 1}"""))
    }

    @Test
    fun signInPrompts() {
        // OpenBrowserHandler in awscli/customizations/sso/utils.py: the device code flow.
        val device = ("Attempting to open your default browser.\nIf the browser does not open or you wish to use a different device to " +
            "authorize this request, open the following URL:\n\nhttps://device.sso.eu-west-1.amazonaws.com/\n\nThen enter the code:\n\nABCD-EFGH\n").lines()
        assertEquals("https://device.sso.eu-west-1.amazonaws.com/" to "ABCD-EFGH", AwsParse.signInPrompt(device))
        // Before the code is printed.
        assertEquals("https://device.sso.eu-west-1.amazonaws.com/" to null, AwsParse.signInPrompt(device.take(4)))
        // The authorization code flow (sso-session profiles, CLI 2.22+): a URL and no code.
        val pkce = "Attempting to open your default browser. If the browser does not open, open the following URL.\n\nhttps://oidc.eu-west-1.amazonaws.com/authorize?response_type=code&client_id=x\n\n".lines()
        assertEquals("https://oidc.eu-west-1.amazonaws.com/authorize?response_type=code&client_id=x" to null, AwsParse.signInPrompt(pkce))
        assertEquals(null to null, AwsParse.signInPrompt(emptyList()))
    }

    @Test
    fun failuresInSettingsWords() {
        assertNull(AwsReasons.of(0, ""))
        // botocore's templates, as the CLI prints them (awscli/errorformat.py: "aws: [ERROR]: <message>").
        assertEquals(
            AwsState.SSO_EXPIRED,
            AwsReasons.of(255, "\naws: [ERROR]: The SSO session associated with this profile has expired or is otherwise invalid. To refresh this SSO session run aws sso login with the corresponding profile.\n")?.state,
        )
        assertEquals(AwsState.SSO_EXPIRED, AwsReasons.of(255, "\naws: [ERROR]: Error loading SSO Token: Token for my-sso does not exist\n")?.state)
        assertEquals(AwsState.SSO_EXPIRED, AwsReasons.of(255, "\naws: [ERROR]: Error when retrieving token from sso: Token has expired and refresh failed\n")?.state)
        // getpass's prompt on standard error, then EOF on the closed standard input: an empty message.
        assertEquals(AwsState.NEEDS_MFA, AwsReasons.of(255, "Enter MFA code for arn:aws:iam::123456789012:mfa/me: \naws: [ERROR]: \n")?.state)
        assertEquals(AwsState.NO_NETWORK, AwsReasons.of(255, "\naws: [ERROR]: Could not connect to the endpoint URL: \"https://sts.amazonaws.com/\"\n")?.state)
        assertEquals(AwsState.NO_NETWORK, AwsReasons.of(255, "\naws: [ERROR]: Connect timeout on endpoint URL: \"https://ec2.eu-west-1.amazonaws.com/\"\n")?.state)
        // ClientError: "An error occurred (<code>) when calling the <operation> operation: <message>"; what it means depends on the call.
        val denied = "\naws: [ERROR]: An error occurred (UnauthorizedOperation) when calling the DescribeInstances operation: You are not authorized to perform this operation.\n"
        assertEquals(AwsState.NO_INSTANCE_PERMISSION, AwsReasons.of(254, denied, AwsState.NO_INSTANCE_PERMISSION)?.state)
        assertEquals(AwsState.FAILED, AwsReasons.of(254, denied)?.state)
        // Anything else: the CLI's last error line, without its prefix.
        val other = AwsReasons.of(253, "\naws: [ERROR]: The config profile (gone) could not be found\n\nAdditional error details:\nsomething\n")!!
        assertEquals(AwsState.FAILED, other.state)
        assertEquals("The config profile (gone) could not be found", other.text)
        assertEquals("boom", AwsReasons.of(1, "warning\nboom\n")!!.text)
        assertEquals("no answer within 30 s", AwsReasons.of(null, "", timeoutMs = 30_000)!!.text)
        assertEquals(AwsState.NO_ANSWER, AwsReasons.of(null, "", timeoutMs = 30_000)!!.state)
    }

    @Test
    fun whatASignInSays() {
        assertEquals("SSO session expired: opens the AWS sign-in page in the browser", AwsRules.signInText(null))
        assertEquals("Starting the sign-in…", AwsRules.signInText(AwsSignIn()))
        assertEquals("Code ABCD-EFGH · confirm in the browser: https://device.sso.eu-west-1.amazonaws.com/", AwsRules.signInText(AwsSignIn("https://device.sso.eu-west-1.amazonaws.com/", "ABCD-EFGH")))
        assertEquals("Confirm in the browser: https://oidc.eu-west-1.amazonaws.com/authorize", AwsRules.signInText(AwsSignIn("https://oidc.eu-west-1.amazonaws.com/authorize")))
        assertEquals("Signed in, checking…", AwsRules.signInText(AwsSignIn(signedIn = true)))
        assertEquals("Sign-in failed: bad start url", AwsRules.signInText(AwsSignIn(error = "bad start url")))
    }

    @Test
    fun offlineChecksKeepTheLastInstances() {
        val web = AwsInstance("i-1", "web-1", "eu-central-1")
        val old = AwsProfile("dev", "111111111111", instances = listOf(web), checking = true)
        val offline = AwsProfile("dev", error = AwsError(AwsState.NO_NETWORK))
        val kept = AwsRules.merge(old, offline)
        assertEquals(listOf(web), kept.instances)
        assertFalse(kept.checking)
        assertEquals("account 111111111111; 1 running instance; not updated: no network", AwsRules.text(kept))
        // Every region without an answer counts too.
        val slow = AwsRules.merge(old, AwsProfile("dev", "111111111111", instancesError = AwsError(AwsState.NO_ANSWER, "no answer within 30 s")))
        assertEquals(listOf(web), slow.instances)
        assertEquals("not updated: no answer within 30 s", AwsRules.notUpdated(slow.notUpdated!!))
        // A real answer replaces it, an expired session too; with nothing earlier, the failure shows.
        val expired = AwsProfile("dev", error = AwsError(AwsState.SSO_EXPIRED))
        assertEquals(expired, AwsRules.merge(kept, expired))
        val fresh = AwsProfile("dev", "111111111111")
        assertEquals(fresh, AwsRules.merge(kept, fresh))
        assertEquals(offline, AwsRules.merge(AwsProfile("dev", checking = true), offline))
        assertEquals(offline, AwsRules.merge(null, offline))
    }

    @Test
    fun checkedAtMostEveryFiveMinutes() {
        assertTrue(AwsRules.due(null, 0, false))
        assertFalse(AwsRules.due(1_000, 1_000 + AwsRules.CHECK_EVERY_MS - 1, false))
        assertTrue(AwsRules.due(1_000, 1_000 + AwsRules.CHECK_EVERY_MS, false))
        assertTrue(AwsRules.due(1_000, 1_001, true))
    }

    @Test
    fun whatTheHomeScreenShows() {
        val web = AwsInstance("i-1", "web-1", "eu-central-1")
        val a = AwsAccounts(
            installed = true,
            profiles = listOf(
                AwsProfile("dev", "111111111111", instances = listOf(web)),
                AwsProfile("empty", "222222222222"),
                AwsProfile("sso", error = AwsError(AwsState.SSO_EXPIRED)),
                AwsProfile("mfa", error = AwsError(AwsState.NEEDS_MFA)),
                AwsProfile("denied", "333333333333", instancesError = AwsError(AwsState.NO_INSTANCE_PERMISSION)),
            ),
        )
        assertEquals(listOf("dev"), AwsRules.withInstances(a).map { it.name })
        assertEquals(listOf("sso"), AwsRules.toSignIn(a))
        assertFalse(AwsRules.checkingFirst(a))
        // The first check: listed, nothing known yet; a profile from the last run's cache shows its instances meanwhile.
        assertTrue(AwsRules.checkingFirst(AwsAccounts(installed = true, profiles = listOf(AwsProfile("new", checking = true)))))
        assertFalse(AwsRules.checkingFirst(AwsAccounts(installed = true, profiles = listOf(a.profiles[0].copy(checking = true)))))
        assertEquals("account 111111111111; 1 running instance", AwsRules.text(a.profiles[0]))
        assertEquals("account 222222222222; 0 running instances", AwsRules.text(a.profiles[1]))
        assertEquals("needs an MFA code", AwsRules.text(a.profiles[3]))
        assertEquals("account 333333333333; no permission to list instances", AwsRules.text(a.profiles[4]))
        assertNull(AwsRules.overall(a))
        assertEquals("AWS CLI not installed", AwsRules.overall(AwsAccounts(installed = false)))
        assertEquals("no profiles", AwsRules.overall(AwsAccounts(installed = true)))
        assertEquals(
            listOf("a", "B", "B"),
            AwsRules.sortInstances(listOf(AwsInstance("3", "B", "us-east-1"), AwsInstance("1", "a", "eu-west-1"), AwsInstance("2", "B", "eu-west-1"))).map { it.name },
        )
    }

    @Test
    fun instancesMatchedToSshEntries() {
        val i = AwsInstance("i-1", "web-1", "eu-central-1", "3.120.0.1", "10.0.0.5", "ec2-3-120-0-1.eu-central-1.compute.amazonaws.com", "ip-10-0-0-5.eu-central-1.compute.internal")
        val hosts = listOf("nas" to "192.168.1.10", "bastion" to "10.0.0.5", "web" to "EC2-3-120-0-1.eu-central-1.compute.amazonaws.com.")
        // The first entry in the configuration's order.
        assertEquals("bastion", AwsSsh.entryFor(i, hosts))
        assertEquals("web", AwsSsh.entryFor(i, hosts.filter { it.first != "bastion" }))
        assertNull(AwsSsh.entryFor(i, listOf("nas" to "192.168.1.10")))
        assertEquals("ssh ec2-3-120-0-1.eu-central-1.compute.amazonaws.com", AwsSsh.command(i))
        assertEquals("ssh 10.0.0.5", AwsSsh.command(AwsInstance("i-2", "db", "eu-central-1", privateIp = "10.0.0.5")))
        assertNull(AwsSsh.command(AwsInstance("i-3", "x", "eu-central-1")))
    }

    @Test
    fun cacheKeepsInstancesNotErrors() {
        val p = listOf(
            AwsProfile("dev", "111111111111", instances = listOf(AwsInstance("i-1", "web\t1", "eu-central-1", publicIp = "3.1.2.3"), AwsInstance("i-2", "i-2", "us-east-1"))),
            AwsProfile("sso", error = AwsError(AwsState.SSO_EXPIRED)),
            AwsProfile("empty", "222222222222"),
        )
        val back = AwsCache.read(AwsCache.write(p))
        assertEquals(listOf("dev", "empty"), back.map { it.name })
        assertEquals("111111111111", back[0].account)
        assertEquals(listOf(AwsInstance("i-1", "web 1", "eu-central-1", publicIp = "3.1.2.3"), AwsInstance("i-2", "i-2", "us-east-1")), back[0].instances)
        // Checked with no instances: known in the next run, so its first check there shows no "checking…".
        assertEquals(AwsProfile("empty", "222222222222"), back[1])
        assertFalse(AwsRules.checkingFirst(AwsAccounts(profiles = listOf(back[1].copy(checking = true)))))
        assertEquals(emptyList<AwsProfile>(), AwsCache.read("garbage\n\n"))
    }
}
