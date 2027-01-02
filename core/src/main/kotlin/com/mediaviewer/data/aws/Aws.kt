package com.mediaviewer.data.aws

import com.mediaviewer.data.Json
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * AWS accounts (spec §5.2 item 10, Linux only): the home screen's *Instances* section and the *AWS* block in
 * Settings. Everything about accounts goes through the `aws` program (AWS CLI v2), one profile of its
 * configuration at a time, so static keys, roles, credential helpers and SSO all work as the CLI has them.
 */
interface AwsSource {
    val accounts: StateFlow<AwsAccounts>

    /**
     * Lists the profiles and checks each, all at once, unless the last check is younger than [AwsRules.CHECK_EVERY_MS]
     * ([force]: Refresh). Blocking; the results go into [accounts] profile by profile.
     */
    fun refresh(force: Boolean)

    /** `aws sso login` for [profile]: opens the sign-in page in the browser; progress goes into [AwsAccounts.signIns]. */
    fun signIn(profile: String)

    fun cancelSignIn(profile: String)

    /**
     * Mounts [bucket] of [profile] beside the SSH hosts ([AwsMounts.name]) and returns its folder: it takes changes
     * until S3 refuses one ([AwsAccounts.readOnlyBuckets]). Throws [java.io.IOException] with the reason.
     */
    suspend fun mount(profile: String, bucket: String): String
}

data class AwsAccounts(
    /** Null before the first check. */
    val installed: Boolean? = null,
    /** Why the profiles couldn't be listed; null when they were. */
    val listError: String? = null,
    val profiles: List<AwsProfile> = emptyList(),
    val signIns: Map<String, AwsSignIn> = emptyMap(),
    /** A check is running: Refresh would start nothing. */
    val checking: Boolean = false,
    /** Mounted buckets ([AwsMounts.name]) S3 refused a change in, with its reason: read-only until mounted again. */
    val readOnlyBuckets: Map<String, String> = emptyMap(),
) {
    /** Why nothing can be changed under the mount named [mount] (a host, container or bucket); null when it can. */
    fun readOnlyReason(mount: String?): String? = mount?.let { readOnlyBuckets[it] }
}

/**
 * What a profile's check found. [error] is null when its credentials work; [account] is then its account id.
 * [instancesError] says why its instances couldn't be listed in any region.
 */
data class AwsProfile(
    val name: String,
    val account: String? = null,
    val error: AwsError? = null,
    val instances: List<AwsInstance> = emptyList(),
    val instancesError: AwsError? = null,
    /** Still being checked: [instances] are the last check's. */
    val checking: Boolean = false,
    /** Why the last check didn't get through (no network, no answer): what it shows is an earlier check's. */
    val notUpdated: AwsError? = null,
    val buckets: List<AwsBucket> = emptyList(),
    /** Why the buckets couldn't be listed. */
    val bucketsError: AwsError? = null,
)

data class AwsInstance(
    val id: String,
    /** The Name tag, or the instance id when it has none. */
    val name: String,
    val region: String,
    val publicIp: String? = null,
    val privateIp: String? = null,
    val publicDns: String? = null,
    val privateDns: String? = null,
) {
    /** `web-1 (eu-central-1)`. */
    val label: String get() = "$name ($region)"

    /** Every address ssh could be pointed at. */
    val addresses: List<String> get() = listOfNotNull(publicIp, privateIp, publicDns, privateDns)
}

/**
 * A running `aws sso login`: the page and code once printed, [error] once it failed; [signedIn] once it succeeded,
 * while the profile is checked again.
 */
data class AwsSignIn(val url: String? = null, val code: String? = null, val error: String? = null, val signedIn: Boolean = false)

/** Why a call failed, in Settings' words. */
enum class AwsState(val text: String) {
    NOT_INSTALLED("AWS CLI not installed"),
    NO_PROFILES("no profiles"),
    SSO_EXPIRED("SSO session expired"),
    NEEDS_MFA("needs an MFA code"),
    NO_INSTANCE_PERMISSION("no permission to list instances"),
    NO_BUCKET_PERMISSION("no permission to list buckets"),
    NO_NETWORK("no network"),
    /** The call didn't end in time: [AwsError.line] says how long it was given. */
    NO_ANSWER(""),
    /** Anything else: the CLI's last error line says it. */
    FAILED(""),
}

data class AwsError(val state: AwsState, val line: String = "") {
    val text: String get() = state.text.ifEmpty { line }
}

/**
 * Temporary or long-term credentials of a profile, from `aws configure export-credentials`. Kept in memory only:
 * [toString] never shows them, so they can't reach a log, an error message or a crash report by accident.
 */
class AwsCredentials(
    val accessKeyId: String,
    val secretAccessKey: String,
    val sessionToken: String?,
    /** Epoch ms; null for long-term keys. */
    val expiresAt: Long?,
) {
    override fun toString(): String = "AwsCredentials(expiresAt=$expiresAt)"
}

/**
 * The command lines, without the leading `aws`. Checked against the AWS CLI v2 source (github.com/aws/aws-cli, branch v2,
 * 2027-01-01): `--no-cli-pager` keeps output off a pager; `--output json` whatever the profile's own output setting.
 */
object AwsCommands {
    private val COMMON = listOf("--no-cli-pager", "--output", "json")

    /** One name per line on standard output (customizations/configure/listprofiles.py); nothing without a configuration. */
    val LIST_PROFILES = listOf("configure", "list-profiles")

    /** The profile's account: `{"UserId": …, "Account": …, "Arn": …}`. Fails as any call with its credentials would. */
    fun identity(profile: String) = listOf("sts", "get-caller-identity", "--profile", profile) + COMMON

    /** The profile's own region, or exit 1 and nothing when it has none. */
    fun region(profile: String) = listOf("configure", "get", "region", "--profile", profile)

    /** The regions enabled for the account (without `--all-regions`, not the opt-in regions left disabled). */
    fun regions(profile: String, region: String) = listOf("ec2", "describe-regions", "--profile", profile, "--region", region) + COMMON

    /** Running instances of one region; the CLI follows the pages itself. */
    fun instances(profile: String, region: String) =
        listOf("ec2", "describe-instances", "--profile", profile, "--region", region, "--filters", "Name=instance-state-name,Values=running") + COMMON

    /** `{"Version": 1, "AccessKeyId", "SecretAccessKey", "SessionToken"?, "Expiration"?}` (customizations/configure/exportcreds.py, CLI 2.9+). */
    fun exportCredentials(profile: String) = listOf("configure", "export-credentials", "--profile", profile, "--format", "process")

    fun signIn(profile: String) = listOf("sso", "login", "--profile", profile)

    /**
     * The account's buckets, every page. `--page-size` (MaxBuckets, customizations/paginate.py) also makes S3 say each
     * bucket's region: `BucketRegion` is only in answers to a request with a parameter (botocore's S3 model).
     */
    fun buckets(profile: String) = listOf("s3api", "list-buckets", "--profile", profile, "--page-size", "1000") + COMMON

    /** For a profile without a region of its own: every account can call `describe-regions` there. */
    const val DEFAULT_REGION = "us-east-1"
}

object AwsParse {
    fun profiles(out: String): List<String> = out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()

    fun account(out: String): String? = Json.str(Json.obj(Json.parse(out))?.get("Account"))?.takeIf { it.isNotEmpty() }

    fun region(out: String): String? = out.trim().takeIf { it.isNotEmpty() && ' ' !in it }

    fun regions(out: String): List<String> =
        Json.list(Json.obj(Json.parse(out))?.get("Regions")).mapNotNull { Json.str(Json.obj(it)?.get("RegionName")) }.sorted()

    /** `describe-instances`: `Reservations[].Instances[]`; only running ones, whatever the filter let through. */
    fun instances(out: String, region: String): List<AwsInstance> {
        val reservations = Json.list(Json.obj(Json.parse(out))?.get("Reservations"))
        return reservations.flatMap { r -> Json.list(Json.obj(r)?.get("Instances")) }.mapNotNull { v ->
            val o = Json.obj(v) ?: return@mapNotNull null
            val id = Json.str(o["InstanceId"])?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val state = Json.str(Json.obj(o["State"])?.get("Name"))
            if (state != null && state != "running") return@mapNotNull null
            val name = Json.list(o["Tags"]).map { Json.obj(it) }
                .firstOrNull { Json.str(it?.get("Key")) == "Name" }?.let { Json.str(it["Value"])?.trim() }?.takeIf { it.isNotEmpty() }
            fun s(k: String) = Json.str(o[k])?.trim()?.takeIf { it.isNotEmpty() }
            AwsInstance(id, name ?: id, region, s("PublicIpAddress"), s("PrivateIpAddress"), s("PublicDnsName"), s("PrivateDnsName"))
        }
    }

    /**
     * `export-credentials --format process`. `Expiration` is Python's `isoformat()` of the expiry time, with its
     * offset (`2027-01-01T12:00:00+00:00`); one without an offset is taken as UTC. Null for anything else.
     */
    fun credentials(out: String): AwsCredentials? {
        val o = Json.obj(Json.parse(out)) ?: return null
        val key = Json.str(o["AccessKeyId"])?.takeIf { it.isNotEmpty() } ?: return null
        val secret = Json.str(o["SecretAccessKey"])?.takeIf { it.isNotEmpty() } ?: return null
        val expires = Json.str(o["Expiration"])?.let { e ->
            try {
                OffsetDateTime.parse(e).toInstant().toEpochMilli()
            } catch (x: DateTimeParseException) {
                try {
                    LocalDateTime.parse(e).toInstant(ZoneOffset.UTC).toEpochMilli()
                } catch (y: DateTimeParseException) {
                    return null
                }
            }
        }
        return AwsCredentials(key, secret, Json.str(o["SessionToken"])?.takeIf { it.isNotEmpty() }, expires)
    }

    /**
     * The sign-in page and code in what `aws sso login` printed so far (customizations/sso/utils.py, OpenBrowserHandler):
     * the first `https://` line is the page; the device code flow then prints `Then enter the code:` and the code
     * a line or two below. The authorization code flow (the default for sso-session profiles since CLI 2.22) has no code.
     */
    fun signInPrompt(lines: List<String>): Pair<String?, String?> {
        val trimmed = lines.map { it.trim() }
        val url = trimmed.firstOrNull { it.startsWith("https://") }
        val codeAt = trimmed.indexOfFirst { it.equals("Then enter the code:", ignoreCase = true) }
        val code = if (codeAt < 0) null else trimmed.drop(codeAt + 1).firstOrNull { it.isNotEmpty() }
        return url to code
    }
}

object AwsReasons {
    /**
     * What a failed call means: [exit] null when it didn't end in time, [err] its standard error, [denied] what an
     * access-denied answer means for this call. Null when it succeeded. The texts are botocore's exception templates
     * (botocore/exceptions.py, botocore/credentials.py in the AWS CLI v2 source); the CLI prints them after `aws: [ERROR]: `.
     */
    fun of(exit: Int?, err: String, denied: AwsState = AwsState.FAILED, timeoutMs: Long = 0): AwsError? {
        if (exit == 0) return null
        if (exit == null) return AwsError(AwsState.NO_ANSWER, "no answer within ${timeoutMs / 1000} s")
        val e = err.lowercase()
        val state = when {
            // getpass's prompt, then EOF on the closed standard input.
            "enter mfa code for" in e -> AwsState.NEEDS_MFA
            // UnauthorizedSSOTokenError, SSOTokenLoadError, and TokenRetrievalError's "Token has expired and refresh failed".
            "the sso session associated with this profile has expired" in e || "error loading sso token" in e ||
                "token has expired and refresh failed" in e -> AwsState.SSO_EXPIRED
            // EndpointConnectionError, ConnectTimeoutError.
            "could not connect to the endpoint url" in e || "connect timeout on endpoint url" in e -> AwsState.NO_NETWORK
            // ClientError: "An error occurred (<code>) when calling the <operation> operation: <message>".
            Regex("""an error occurred \((unauthorizedoperation|accessdenied|accessdeniedexception|unauthorizedaccess)\)""").containsMatchIn(e) -> denied
            else -> AwsState.FAILED
        }
        return AwsError(state, if (state == AwsState.FAILED) lastLine(err) else "")
    }

    /** The line with `aws: [ERROR]:`, without it; else the last line that isn't empty. */
    fun lastLine(err: String): String {
        val lines = err.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val marked = lines.lastOrNull { "[ERROR]:" in it }?.substringAfter("[ERROR]:")?.trim()?.takeIf { it.isNotEmpty() }
        return marked ?: lines.lastOrNull() ?: "the AWS CLI failed without a message"
    }
}

object AwsRules {
    /** A profile is checked at most this often, except by Refresh. */
    const val CHECK_EVERY_MS = 5 * 60_000L

    fun due(lastCheck: Long?, now: Long, force: Boolean): Boolean = force || lastCheck == null || now - lastCheck >= CHECK_EVERY_MS

    /** Profiles of the *Instances* section: valid credentials and at least one running instance, in the configuration's order. */
    fun withInstances(a: AwsAccounts): List<AwsProfile> = a.profiles.filter { it.error == null && it.instances.isNotEmpty() }

    /** A profile is being checked with nothing earlier to show for it: the home screen says *checking…* meanwhile. */
    fun checkingFirst(a: AwsAccounts): Boolean = a.profiles.any { it.checking && it.account == null && it.error == null }

    /** Profiles that get a *Sign in to <profile>* row. */
    fun toSignIn(a: AwsAccounts): List<String> = a.profiles.filter { it.error?.state == AwsState.SSO_EXPIRED }.map { it.name }

    /**
     * A profile's new check [new] in place of [old]: when it failed for want of a network or an answer, [old]'s account
     * and instances stay, marked as not updated, so a laptop offline keeps its list; else [new].
     */
    fun merge(old: AwsProfile?, new: AwsProfile): AwsProfile {
        if (old?.account == null || old.error != null) return new
        fun offline(e: AwsError?) = e?.state == AwsState.NO_NETWORK || e?.state == AwsState.NO_ANSWER
        if (offline(new.error)) return old.copy(checking = false, notUpdated = new.error)
        var p = new
        if (offline(new.instancesError)) p = p.copy(instances = old.instances, instancesError = old.instancesError, notUpdated = new.instancesError)
        if (offline(new.bucketsError)) p = p.copy(buckets = old.buckets, bucketsError = old.bucketsError, notUpdated = p.notUpdated ?: new.bucketsError)
        return p
    }

    /** Profiles of the *Buckets* section: valid credentials and at least one bucket, in the configuration's order. */
    fun withBuckets(a: AwsAccounts): List<AwsProfile> = a.profiles.filter { it.error == null && it.buckets.isNotEmpty() }

    fun sortInstances(list: List<AwsInstance>): List<AwsInstance> = list.sortedWith(compareBy({ it.name.lowercase() }, { it.region }, { it.id }))

    /** Settings' line for a profile, in plain words. */
    fun text(p: AwsProfile): String {
        p.error?.let { return it.text }
        if (p.account == null) return "not checked yet"
        val n = p.instances.size
        val instances = p.instancesError?.text ?: if (n == 1) "1 running instance" else "$n running instances"
        val b = p.buckets.size
        val buckets = p.bucketsError?.text ?: if (b == 0) null else if (b == 1) "1 bucket" else "$b buckets"
        return "account ${p.account}; $instances" + (buckets?.let { "; $it" } ?: "") + (p.notUpdated?.let { "; ${notUpdated(it)}" } ?: "")
    }

    /** What an SSO profile's sign-in is at, on its row on the home screen and in Settings; [s] null when none is running. */
    fun signInText(s: AwsSignIn?): String = when {
        s == null -> "SSO session expired: opens the AWS sign-in page in the browser"
        s.error != null -> "Sign-in failed: ${s.error}"
        s.signedIn -> "Signed in, checking…"
        s.url == null -> "Starting the sign-in…"
        // The code first: the page's address is long and may be cut.
        s.code != null -> "Code ${s.code} · confirm in the browser: ${s.url}"
        else -> "Confirm in the browser: ${s.url}"
    }

    /** `not updated: no network`. */
    fun notUpdated(e: AwsError): String = "not updated: ${e.text}"

    /** Settings' line when there is nothing per profile to say; null when there is. */
    fun overall(a: AwsAccounts): String? = when {
        a.installed == null -> "not checked yet: the home screen checks when it opens"
        a.installed == false -> AwsState.NOT_INSTALLED.text
        a.listError != null -> a.listError
        a.profiles.isEmpty() -> AwsState.NO_PROFILES.text
        else -> null
    }
}

/** Instances matched to the SSH configuration. */
object AwsSsh {
    /**
     * The first alias of [hostNames] (alias → the HostName `ssh -G` resolved, in the configuration's order) that points
     * at one of [i]'s public or private IPs or DNS names; null when none does.
     */
    fun entryFor(i: AwsInstance, hostNames: List<Pair<String, String>>): String? {
        val mine = i.addresses.map { it.lowercase().trimEnd('.') }.toSet()
        return hostNames.firstOrNull { (_, host) -> host.lowercase().trimEnd('.') in mine }?.first
    }

    /** *Copy SSH command* for an instance no entry points at: its public address if it has one, else its private one. */
    fun command(i: AwsInstance): String? = (i.publicDns ?: i.publicIp ?: i.privateIp ?: i.privateDns)?.let { "ssh $it" }
}

/**
 * The last check's instances and buckets, kept between runs so the sections show at once: one tab-separated line per
 * instance, `profile account id name region publicIp privateIp publicDns privateDns` (empty for none), and one per
 * bucket, `b profile account name region`. A profile checked with no instances gets one instance line with only its
 * name and account, so the next run doesn't take it for one never checked. No credentials.
 */
object AwsCache {
    private fun line(fields: List<String?>) = fields.joinToString("\t") { it.orEmpty().replace('\t', ' ').replace('\n', ' ') } + "\n"

    fun write(profiles: List<AwsProfile>): String = buildString {
        for (p in profiles) {
            if (p.error != null || p.account == null) continue
            if (p.instances.isEmpty()) append(line(listOf(p.name, p.account) + List(7) { null }))
            for (i in p.instances) append(line(listOf(p.name, p.account, i.id, i.name, i.region, i.publicIp, i.privateIp, i.publicDns, i.privateDns)))
            for (b in p.buckets) append(line(listOf(BUCKET, p.name, p.account, b.name, b.region)))
        }
    }

    fun read(text: String): List<AwsProfile> {
        val byProfile = LinkedHashMap<String, AwsProfile>()
        fun profile(name: String, account: String) = byProfile.getOrPut(name) { AwsProfile(name, account) }
        for (line in text.lineSequence()) {
            val f = line.split('\t')
            fun o(k: Int) = f[k].takeIf { it.isNotEmpty() }
            when {
                f.size == 5 && f[0] == BUCKET && f[1].isNotEmpty() && f[2].isNotEmpty() && f[3].isNotEmpty() -> {
                    val p = profile(f[1], f[2])
                    byProfile[f[1]] = p.copy(buckets = p.buckets + AwsBucket(f[3], o(4)))
                }
                f.size == 9 && f[0].isNotEmpty() && f[1].isNotEmpty() -> {
                    val p = profile(f[0], f[1])
                    if (f[2].isNotEmpty()) byProfile[f[0]] = p.copy(instances = p.instances + AwsInstance(f[2], f[3].ifEmpty { f[2] }, f[4], o(5), o(6), o(7), o(8)))
                }
            }
        }
        return byProfile.values.toList()
    }

    private const val BUCKET = "b"
}
