package com.mediaviewer.desktop

import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.aws.AwsCache
import com.mediaviewer.data.aws.AwsCommands
import com.mediaviewer.data.aws.AwsError
import com.mediaviewer.data.aws.AwsInstance
import com.mediaviewer.data.aws.AwsParse
import com.mediaviewer.data.aws.AwsProfile
import com.mediaviewer.data.aws.AwsReasons
import com.mediaviewer.data.aws.AwsRules
import com.mediaviewer.data.aws.AwsSignIn
import com.mediaviewer.data.aws.AwsSource
import com.mediaviewer.data.aws.AwsCredentials
import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.aws.AwsState
import com.mediaviewer.data.aws.S3Files
import com.mediaviewer.data.sftp.SftpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import com.mediaviewer.data.aws.S3Parse
import com.mediaviewer.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "AwsProfiles"

/** The `aws` program (AWS CLI v2). Tests put a fake in its place. */
interface AwsRunner {
    /**
     * Runs `aws` with [args], its standard input closed and without a terminal, so a profile that asks for an MFA code
     * fails at once instead of waiting. Null when it can't be started or didn't end within [timeoutMs] (it is killed then).
     */
    fun run(args: List<String>, timeoutMs: Long): SshRunner.Result?

    fun installed(): Boolean

    /**
     * Starts `aws` with [args] as [run] does, without a timeout: [onLine] gets each line it prints (standard output and
     * error), [onEnd] its exit code once it ends. Closing the handle kills it. Null when it can't be started.
     */
    fun watch(args: List<String>, onLine: (String) -> Unit, onEnd: (Int) -> Unit): AutoCloseable?
}

object ProcessAwsRunner : AwsRunner {
    /**
     * `setsid`: the MFA prompt is Python's getpass, which reads /dev/tty before standard input; without a controlling
     * terminal it falls back to the closed standard input and fails. AWS_PAGER keeps output off a pager on old CLIs too.
     */
    private fun command(args: List<String>) = listOf("setsid", "aws") + args

    private val env = mapOf("AWS_PAGER" to "")

    override fun run(args: List<String>, timeoutMs: Long): SshRunner.Result? = ProcessSshRunner.run(command(args), timeoutMs, env)

    override fun installed(): Boolean = ProcessSshRunner.has("aws") && ProcessSshRunner.has("setsid")

    override fun watch(args: List<String>, onLine: (String) -> Unit, onEnd: (Int) -> Unit): AutoCloseable? =
        ProcessSshRunner.stream(command(args), onLine, onEnd, env = env, closeInput = true)
}

/**
 * AWS profiles and their running instances (spec §5.2 item 10). Every profile is checked at once, each call with a
 * timeout; within a profile, every enabled region is queried at once. The last result is kept in [cacheFile] so the
 * home screen shows it at once; it is replaced profile by profile as the new one arrives.
 */
class AwsProfiles(
    private val runner: AwsRunner = ProcessAwsRunner,
    private val cacheFile: File? = File(DesktopPaths.cache, "aws-instances.tsv"),
    private val timeouts: Timeouts = Timeouts(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Where buckets are mounted, beside the SSH hosts; null without sshfs. */
    private val mounts: SshHosts? = null,
    private val uploads: File = File(DesktopPaths.cache, "aws-uploads"),
) : AwsSource {
    /** In ms; tests shorten them. */
    data class Timeouts(
        /** A call that reads the configuration only. */
        val local: Long = 10_000L,
        /** A call to AWS: it may refresh a role's or SSO's credentials first. */
        val remote: Long = 30_000L,
    )

    private val _accounts = MutableStateFlow(AwsAccounts(profiles = readCache()))
    override val accounts: StateFlow<AwsAccounts> = _accounts.asStateFlow()

    private val pool = Executors.newCachedThreadPool(com.mediaviewer.data.blockingThreads("aws"))
    // Each `aws` is a Python process of ~50-100 MB: profiles × regions at once would be dozens. The wait for a turn
    // is not part of a call's timeout.
    private val turns = Semaphore(MAX_RUNNING)
    private val running = AtomicBoolean(false)
    @Volatile private var lastCheck: Long? = null

    private fun readCache(): List<AwsProfile> = try {
        cacheFile?.takeIf { it.isFile }?.let { AwsCache.read(it.readText()) }.orEmpty()
    } catch (e: IOException) {
        Log.w(TAG, "Can't read ${cacheFile?.path}", e)
        emptyList()
    }

    private fun writeCache(profiles: List<AwsProfile>) {
        val f = cacheFile ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(AwsCache.write(profiles))
            if (!tmp.renameTo(f)) throw IOException("can't replace ${f.path}")
        } catch (e: IOException) {
            Log.w(TAG, "Can't write ${f.path}", e)
        }
    }

    override fun refresh(force: Boolean) {
        if (!AwsRules.due(lastCheck, clock(), force)) return
        // One check at a time; a Refresh during one waits for nothing and starts nothing.
        if (!running.compareAndSet(false, true)) return
        try {
            lastCheck = clock()
            // Shown at once: listing the profiles may take a while before each is marked as checked.
            _accounts.update { a -> a.copy(checking = true, profiles = a.profiles.map { it.copy(checking = true) }) }
            checkAll()
        } finally {
            _accounts.update { it.copy(checking = false) }
            running.set(false)
        }
    }

    private fun checkAll() {
        if (!runner.installed()) {
            _accounts.update { it.copy(installed = false, listError = null, profiles = emptyList()) }
            writeCache(emptyList())
            return
        }
        val list = call(AwsCommands.LIST_PROFILES, timeouts.local)
        list.error?.let { e ->
            _accounts.update { it.copy(installed = true, listError = e.text, profiles = emptyList()) }
            return
        }
        val names = AwsParse.profiles(list.out)
        // The last result stays on screen, marked as being checked, until each profile's new one arrives.
        _accounts.update { a ->
            val old = a.profiles.associateBy { it.name }
            a.copy(installed = true, listError = null, profiles = names.map { n -> (old[n] ?: AwsProfile(n)).copy(checking = true) })
        }
        names.map { n -> pool.submit(Callable { put(check(n)) }) }.forEach { it.get() }
        writeCache(_accounts.value.profiles)
    }

    /** [p] in place of the profile's last result, which stays when [p] failed offline ([AwsRules.merge]). */
    private fun put(p: AwsProfile) {
        _accounts.update { a -> a.copy(profiles = a.profiles.map { if (it.name == p.name) AwsRules.merge(it, p) else it }) }
    }

    /** An `aws` call's standard output, and why it failed; [denied] is the state for an access denied. */
    private class Answer(val out: String, val error: AwsError?)

    private fun call(args: List<String>, timeoutMs: Long, denied: AwsState = AwsState.FAILED): Answer {
        turns.acquire()
        val r = try {
            runner.run(args, timeoutMs)
        } finally {
            turns.release()
        }
        return Answer(r?.out.orEmpty(), AwsReasons.of(r?.exit, r?.err.orEmpty(), denied, timeoutMs))
    }

    /** Blocking: the account, then its buckets and the running instances of every enabled region, at once. */
    private fun check(profile: String): AwsProfile {
        val id = call(AwsCommands.identity(profile), timeouts.remote)
        id.error?.let { e ->
            if (e.state == AwsState.FAILED) Log.d(TAG, "$profile: ${e.line}")
            return AwsProfile(profile, error = e)
        }
        val account = AwsParse.account(id.out) ?: return AwsProfile(profile, error = AwsError(AwsState.FAILED, "no account in the AWS CLI's answer"))
        val buckets = pool.submit(Callable { call(AwsCommands.buckets(profile), timeouts.remote, AwsState.NO_BUCKET_PERMISSION) })
        val (instances, instancesError) = instancesOf(profile)
        val b = buckets.get()
        return AwsProfile(
            profile, account, instances = instances, instancesError = instancesError,
            buckets = if (b.error == null) S3Parse.buckets(b.out) else emptyList(), bucketsError = b.error,
        )
    }

    /** The running instances of every enabled region, sorted, or why none could be listed. */
    private fun instancesOf(profile: String): Pair<List<AwsInstance>, AwsError?> {
        val own = call(AwsCommands.region(profile), timeouts.local).takeIf { it.error == null }?.let { AwsParse.region(it.out) }
        val rs = call(AwsCommands.regions(profile, own ?: AwsCommands.DEFAULT_REGION), timeouts.remote, AwsState.NO_INSTANCE_PERMISSION)
        rs.error?.let { e -> return emptyList<AwsInstance>() to e }
        val regions = AwsParse.regions(rs.out)
        val results: List<Future<Pair<List<AwsInstance>?, AwsError?>>> = regions.map { r ->
            pool.submit<Pair<List<AwsInstance>?, AwsError?>> {
                val res = call(AwsCommands.instances(profile, r), timeouts.remote, AwsState.NO_INSTANCE_PERMISSION)
                if (res.error != null) null to res.error else AwsParse.instances(res.out, r) to null
            }
        }
        val answers = results.map { it.get() }
        val instances = answers.mapNotNull { it.first }.flatten()
        // A region that failed while others answered is left out (and logged); the profile says why only when none answered.
        val failed = answers.mapNotNull { it.second }
        if (failed.isNotEmpty()) Log.d(TAG, "$profile: ${failed.size} of ${regions.size} regions failed: ${failed.first().text}")
        val error = if (regions.isNotEmpty() && failed.size == regions.size) failed.first() else null
        return AwsRules.sortInstances(instances) to error
    }

    /** A running `aws sso login`; its place is taken before the process starts, so one that ends at once still frees it. */
    private class Running {
        val cancelled = AtomicBoolean(false)
        @Volatile var handle: AutoCloseable? = null

        fun close() {
            cancelled.set(true)
            handle?.close()
        }
    }

    private val signIns = ConcurrentHashMap<String, Running>()

    override fun signIn(profile: String) {
        val run = Running()
        if (signIns.putIfAbsent(profile, run) != null) return
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        setSignIn(profile, AwsSignIn())
        val handle = runner.watch(AwsCommands.signIn(profile), onLine = { line ->
            lines.add(line)
            val (url, code) = AwsParse.signInPrompt(lines.toList())
            setSignIn(profile, AwsSignIn(url, code))
        }, onEnd = { exit ->
            when {
                run.cancelled.get() -> {
                    signIns.remove(profile, run)
                    setSignIn(profile, null)
                }
                // Its place stays taken until the profile is checked again, so a click meanwhile starts no second sign-in.
                // Every other expired profile is checked too: those of the same SSO session share the new token.
                exit == 0 -> {
                    setSignIn(profile, AwsSignIn(signedIn = true))
                    val names = (listOf(profile) + AwsRules.toSignIn(_accounts.value)).distinct()
                    _accounts.update { a -> a.copy(profiles = a.profiles.map { if (it.name in names) it.copy(checking = true) else it }) }
                    pool.execute {
                        try {
                            names.map { n -> pool.submit(Callable { put(check(n)) }) }.forEach { it.get() }
                            writeCache(_accounts.value.profiles)
                        } finally {
                            signIns.remove(profile, run)
                            setSignIn(profile, null)
                        }
                    }
                }
                else -> {
                    signIns.remove(profile, run)
                    setSignIn(profile, AwsSignIn(error = AwsReasons.lastLine(lines.joinToString("\n"))))
                }
            }
        })
        if (handle == null) {
            signIns.remove(profile, run)
            setSignIn(profile, AwsSignIn(error = "can't run the AWS CLI"))
            return
        }
        run.handle = handle
        // Cancelled while it was starting.
        if (run.cancelled.get()) handle.close()
    }

    override fun cancelSignIn(profile: String) {
        val r = signIns.remove(profile)
        if (r != null) r.close() else setSignIn(profile, null)
    }

    private val credentialsCache = ConcurrentHashMap<String, AwsCredentials>()

    /**
     * [profile]'s credentials for S3, from `aws configure export-credentials` (CLI 2.9+): kept in memory only, until
     * [CREDENTIALS_MARGIN_MS] before they expire or [fresh] asks for new ones. Blocking; throws [IOException] with the reason.
     */
    private fun credentials(profile: String, fresh: Boolean): AwsCredentials {
        if (!fresh) credentialsCache[profile]?.takeIf { c -> c.expiresAt.let { it == null || it - clock() > CREDENTIALS_MARGIN_MS } }?.let { return it }
        val r = call(AwsCommands.exportCredentials(profile), timeouts.remote)
        r.error?.let { throw IOException("no credentials for $profile: ${it.text}") }
        val c = AwsParse.credentials(r.out) ?: throw IOException("the AWS CLI gave no credentials for $profile (it needs version 2.9 or later)")
        credentialsCache[profile] = c
        return c
    }

    override suspend fun mount(profile: String, bucket: String): String {
        val m = mounts ?: throw IOException("browsing a bucket needs sshfs (the sshfs package)")
        if ('/' in profile) throw IOException("a profile whose name has a / can't have a folder")
        val region = _accounts.value.profiles.firstOrNull { it.name == profile }?.buckets?.firstOrNull { it.name == bucket }?.region
        // Fetched first, so a profile that can't give them fails here with the CLI's reason, not as a folder that won't list.
        runInterruptible(Dispatchers.IO) {
            credentials(profile, fresh = false)
            if (!uploads.isDirectory && !uploads.mkdirs()) throw IOException("can't create ${uploads.path}")
        }
        val name = AwsMounts.name(profile, bucket)
        _accounts.update { it.copy(readOnlyBuckets = it.readOnlyBuckets - name) }
        val files = S3Files(bucket, region, { fresh -> credentials(profile, fresh) }, onReadOnly = { why -> _accounts.update { it.copy(readOnlyBuckets = it.readOnlyBuckets + (name to why)) } })
        return m.mountServed(name, serve = { input, output -> SftpServer(files, uploads).serve(input, output) }, onEnd = {}, checkModes = true, pages = files)
    }

    /** Ends every sign-in still waiting for the browser: on quitting, `aws sso login` would wait on after the app. */
    fun close() {
        signIns.values.forEach { it.close() }
        signIns.clear()
    }

    private fun setSignIn(profile: String, s: AwsSignIn?) {
        _accounts.update { a -> a.copy(signIns = if (s == null) a.signIns - profile else a.signIns + (profile to s)) }
    }
}

private const val MAX_RUNNING = 8

/** Credentials this close to their expiry are fetched again: a listing or a read may take a while. */
private const val CREDENTIALS_MARGIN_MS = 5 * 60_000L
