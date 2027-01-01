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
import com.mediaviewer.data.aws.AwsState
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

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
    fun start(args: List<String>, onLine: (String) -> Unit, onEnd: (Int) -> Unit): AutoCloseable?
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

    override fun start(args: List<String>, onLine: (String) -> Unit, onEnd: (Int) -> Unit): AutoCloseable? {
        val p = try {
            ProcessBuilder(command(args)).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't run aws", e)
            return null
        }
        p.outputStream.close()
        thread(isDaemon = true, name = "aws ${args.take(2).joinToString(" ")}") {
            try {
                p.inputStream.bufferedReader().forEachLine(onLine)
            } catch (e: IOException) {
                // Killed.
            }
            onEnd(p.waitFor())
        }
        return AutoCloseable { p.destroy() }
    }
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
            checkAll()
        } finally {
            running.set(false)
        }
    }

    private fun checkAll() {
        if (!runner.installed()) {
            _accounts.update { it.copy(installed = false, listError = null, profiles = emptyList()) }
            writeCache(emptyList())
            return
        }
        val list = runner.run(AwsCommands.LIST_PROFILES, timeouts.local)
        AwsReasons.of(list?.exit, list?.err.orEmpty(), timeoutMs = timeouts.local)?.let { e ->
            _accounts.update { it.copy(installed = true, listError = e.text, profiles = emptyList()) }
            return
        }
        val names = AwsParse.profiles(list!!.out)
        // The last result stays on screen, marked as being checked, until each profile's new one arrives.
        _accounts.update { a ->
            val old = a.profiles.associateBy { it.name }
            a.copy(installed = true, listError = null, profiles = names.map { n -> (old[n] ?: AwsProfile(n)).copy(checking = true) })
        }
        names.map { n -> pool.submit(Callable { put(check(n)) }) }.forEach { it.get() }
        writeCache(_accounts.value.profiles)
    }

    private fun put(p: AwsProfile) {
        _accounts.update { a -> a.copy(profiles = a.profiles.map { if (it.name == p.name) p else it }) }
    }

    /** Blocking: the account, then the running instances of every enabled region. */
    private fun check(profile: String): AwsProfile {
        val id = runner.run(AwsCommands.identity(profile), timeouts.remote)
        AwsReasons.of(id?.exit, id?.err.orEmpty(), timeoutMs = timeouts.remote)?.let { e ->
            if (e.state == AwsState.FAILED) Log.d(TAG, "$profile: ${e.line}")
            return AwsProfile(profile, error = e)
        }
        val account = AwsParse.account(id!!.out) ?: return AwsProfile(profile, error = AwsError(AwsState.FAILED, "no account in the AWS CLI's answer"))
        val own = runner.run(AwsCommands.region(profile), timeouts.local)?.takeIf { it.exit == 0 }?.let { AwsParse.region(it.out) }
        val rs = runner.run(AwsCommands.regions(profile, own ?: AwsCommands.DEFAULT_REGION), timeouts.remote)
        AwsReasons.of(rs?.exit, rs?.err.orEmpty(), AwsState.NO_INSTANCE_PERMISSION, timeouts.remote)?.let { e ->
            return AwsProfile(profile, account, instancesError = e)
        }
        val regions = AwsParse.regions(rs!!.out)
        val results: List<Future<Pair<List<AwsInstance>?, AwsError?>>> = regions.map { r ->
            pool.submit<Pair<List<AwsInstance>?, AwsError?>> {
                val res = runner.run(AwsCommands.instances(profile, r), timeouts.remote)
                val e = AwsReasons.of(res?.exit, res?.err.orEmpty(), AwsState.NO_INSTANCE_PERMISSION, timeouts.remote)
                if (e != null) null to e else AwsParse.instances(res!!.out, r) to null
            }
        }
        val answers = results.map { it.get() }
        val instances = answers.mapNotNull { it.first }.flatten()
        // A region that failed while others answered is left out (and logged); the profile says why only when none answered.
        val failed = answers.mapNotNull { it.second }
        if (failed.isNotEmpty()) Log.d(TAG, "$profile: ${failed.size} of ${regions.size} regions failed: ${failed.first().text}")
        val error = if (regions.isNotEmpty() && failed.size == regions.size) failed.first() else null
        return AwsProfile(profile, account, instances = AwsRules.sortInstances(instances), instancesError = error)
    }

    private val signIns = ConcurrentHashMap<String, AutoCloseable>()

    override fun signIn(profile: String) {
        if (signIns.containsKey(profile)) return
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val cancelled = AtomicBoolean(false)
        setSignIn(profile, AwsSignIn())
        val handle = runner.start(AwsCommands.signIn(profile), onLine = { line ->
            lines.add(line)
            val (url, code) = AwsParse.signInPrompt(lines.toList())
            setSignIn(profile, AwsSignIn(url, code))
        }, onEnd = { exit ->
            signIns.remove(profile)
            when {
                cancelled.get() -> setSignIn(profile, null)
                exit == 0 -> {
                    setSignIn(profile, null)
                    pool.execute { put(check(profile)).also { writeCache(_accounts.value.profiles) } }
                }
                else -> setSignIn(profile, AwsSignIn(error = AwsReasons.lastLine(lines.joinToString("\n"))))
            }
        })
        if (handle == null) {
            setSignIn(profile, AwsSignIn(error = "can't run the AWS CLI"))
            return
        }
        signIns[profile] = AutoCloseable {
            cancelled.set(true)
            handle.close()
        }
    }

    override fun cancelSignIn(profile: String) {
        val h = signIns.remove(profile)
        if (h != null) h.close() else setSignIn(profile, null)
    }

    private fun setSignIn(profile: String, s: AwsSignIn?) {
        _accounts.update { a -> a.copy(signIns = if (s == null) a.signIns - profile else a.signIns + (profile to s)) }
    }
}
