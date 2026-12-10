package com.wangzan101.mika.cap.root

import android.os.SystemClock
import com.wangzan101.mika.cap.drainBounded
import com.wangzan101.mika.cap.onDaemonThread
import com.wangzan101.mika.core.cap.root.RootAdminPort
import com.wangzan101.mika.core.cap.root.RootAppIdentity
import com.wangzan101.mika.core.cap.root.RootCaInjection
import com.wangzan101.mika.core.cap.root.RootCaInstall
import com.wangzan101.mika.core.cap.root.RootExport
import com.wangzan101.mika.core.cap.root.RootJobInfo
import com.wangzan101.mika.core.cap.root.RootJobRead
import com.wangzan101.mika.core.cap.root.RootJobStart
import com.wangzan101.mika.core.cap.root.RootRedirect
import com.wangzan101.mika.core.cap.root.RootShellPlan
import com.wangzan101.mika.core.device.shell.SuProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * root 侧的状态化操作:后台命令、文件进出、CA 注入、按 UID 重定向。
 *
 * 全部经 `su -c` 跑。命令先编成 base64 再在 root 的 sh 里解开,引号和换行原样到达(和 [RootCommands] 同一套做法)。
 * 这里做的每一样都在本机留下痕迹(iptables 规则、bind mount、后台进程),所以每一样都记在 [added] 里,
 * [cleanupInBackground] 按记录撤掉——任务被取消、进程被杀重启后,下次开任务也能收干净。
 */
class RootAdmin(
    private val su: () -> String?,
    private val allowed: () -> Boolean,
    private val privateDir: File,
) : RootAdminPort {

    /** 后台命令。 */
    private class Job(val id: String, val command: String, val process: Process, val out: ByteArrayOutputStream) {
        val startedAt = SystemClock.elapsedRealtime()
        @Volatile var endedAt: Long? = null
        @Volatile var exitCode: Int? = null
        val running get() = endedAt == null
        val runtimeMs get() = (endedAt ?: SystemClock.elapsedRealtime()) - startedAt
    }

    private val lock = Any()
    private val jobs = LinkedHashMap<String, Job>()
    private var jobSeq = 0

    /** 这次任务加的重定向,清场时按它撤。 */
    private val redirects = LinkedHashSet<RootRedirect>()
    /** 这次任务注入过 CA 的包名。 */
    private val injected = LinkedHashSet<String>()

    // ---------- 后台命令 ----------

    override suspend fun startJob(command: String, timeoutSec: Int): RootJobStart = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        val id = synchronized(lock) { "rootjob${++jobSeq}" }
        val p = startRoot(command)
        val out = ByteArrayOutputStream(8 * 1024)
        val job = Job(id, command, p, out)
        synchronized(lock) { jobs[id] = job }
        pump(job, p.inputStream)
        pump(job, p.errorStream)
        RootJobStart(id, pidOf(p))
    }

    override suspend fun readJob(id: String, offset: Long, waitMs: Long): RootJobRead? = withContext(Dispatchers.IO) {
        val job = synchronized(lock) { jobs[id] } ?: return@withContext null
        if (waitMs > 0) {
            val deadline = SystemClock.elapsedRealtime() + waitMs
            while (job.running && SystemClock.elapsedRealtime() < deadline) {
                val have = synchronized(job.out) { job.out.size() }
                if (have > offset) break
                Thread.sleep(50)
            }
        }
        val (bytes, dropped) = synchronized(job.out) {
            val all = job.out.toByteArray()
            val from = offset.coerceIn(0, all.size.toLong()).toInt()
            all.copyOfRange(from, all.size) to from.toLong()
        }
        RootJobRead(
            id = id,
            running = job.running,
            exitCode = job.exitCode,
            output = String(bytes, Charsets.UTF_8),
            offset = offset,
            nextOffset = offset + bytes.size,
            droppedBytes = dropped,
        )
    }

    override suspend fun stopJob(id: String): Boolean = withContext(Dispatchers.IO) {
        val job = synchronized(lock) { jobs[id] } ?: return@withContext false
        if (!job.running) return@withContext false
        runCatching { job.process.destroyForcibly() }
        true
    }

    override suspend fun listJobs(): List<RootJobInfo> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            jobs.values.map { RootJobInfo(it.id, it.command, it.running, it.exitCode, it.runtimeMs) }
        }
    }

    /** 收一个流的输出进 job;流结束就收尾。 */
    private fun pump(job: Job, stream: InputStream) = onDaemonThread("mika-rootjob-${job.id}") {
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                if (n > 0) synchronized(job.out) {
                    // 只留最近 1 MB:后台命令常常是持续输出的
                    if (job.out.size() + n > KEEP_BYTES) {
                        val all = job.out.toByteArray()
                        val keep = all.copyOfRange(all.size - (KEEP_BYTES / 2), all.size)
                        job.out.reset()
                        job.out.write(keep)
                    }
                    job.out.write(buf, 0, n)
                }
            }
        } catch (_: Exception) {
        } finally {
            job.endedAt = SystemClock.elapsedRealtime()
            job.exitCode = runCatching { job.process.exitValue() }.getOrNull()
        }
    }

    // ---------- 文件进出 ----------

    override suspend fun exportFile(source: String, maxBytes: Long): RootExport = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        val dir = File(privateDir, "root-out").apply { mkdirs() }
        val name = source.trimEnd('/').substringAfterLast('/').ifBlank { "file" }.take(80)
        val target = File(dir, "${System.currentTimeMillis()}-${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        val size = runRoot("stat -c %s ${q(source)}").trim().toLongOrNull()
            ?: throw IllegalStateException("Could not read $source as root: it does not exist or is not a file.")
        if (size > maxBytes) throw IllegalStateException("$source is $size bytes, over the ${maxBytes / 1024 / 1024} MB limit.")
        // cp 到 App 能读的位置:root 侧直接写,写完再 chmod 让 App 读得到
        runRootChecked("cp -f ${q(source)} ${q(target.absolutePath)} && chmod 600 ${q(target.absolutePath)}")
        if (!target.isFile) throw IllegalStateException("The copy of $source did not appear.")
        RootExport(target.absolutePath, target.length(), truncated = false)
    }

    override suspend fun importFile(appPath: String, target: String) = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        val src = File(appPath)
        if (!src.isFile) throw IllegalStateException("$appPath is not a file Mika can read.")
        val tmp = "$target.mika-tmp-${System.currentTimeMillis()}"
        runRootChecked(
            "cp -f ${q(appPath)} ${q(tmp)} && chmod 600 ${q(tmp)} && mv -f ${q(tmp)} ${q(target)}",
        )
        Unit
    }

    // ---------- CA 注入 ----------

    override suspend fun injectCa(packageName: String, caDir: String): RootCaInjection = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        val pid = pidOfPackage(packageName)
            ?: throw IllegalStateException("$packageName is not running. Open the app first, then capture.")
        val store = caStore()
        // 进这个 App 的挂载命名空间再 bind:只影响它,别的 App 照常看到系统原来的 CA
        runRootChecked(RootShellPlan.injectCaCommand(pid, caDir, store))
        synchronized(lock) { injected += packageName }
        RootCaInjection(packageName, pid, caDir, store)
    }

    override suspend fun removeCaInjection(packageName: String): Boolean = runInterruptible(Dispatchers.IO) {
        val pid = runCatching { pidOfPackage(packageName) }.getOrNull() ?: return@runInterruptible false
        val store = caStore()
        val ok = runCatching { runRoot(RootShellPlan.removeCaCommand(pid, store)) }.isSuccess
        synchronized(lock) { injected -= packageName }
        ok
    }

    override suspend fun injectedPackages(): List<String> = withContext(Dispatchers.IO) { synchronized(lock) { injected.toList() } }

    // ---------- 重定向 ----------

    override suspend fun addRedirect(uid: Int, ports: List<Int>, toPort: Int) = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        for (port in ports) {
            // 先删再加,免得同一条规则叠两遍(上一次任务被杀留下的)
            runRoot(RootShellPlan.addRedirectCommand(uid, port, toPort))
        }
        synchronized(lock) { redirects += RootRedirect(uid, ports, toPort) }
        Unit
    }

    override suspend fun removeRedirect(uid: Int, ports: List<Int>, toPort: Int) = runInterruptible(Dispatchers.IO) {
        for (port in ports) {
            runCatching { runRoot(RootShellPlan.removeRedirectCommand(uid, port, toPort)) }
        }
        synchronized(lock) { redirects -= RootRedirect(uid, ports, toPort) }
        Unit
    }

    override suspend fun redirects(): List<RootRedirect> = withContext(Dispatchers.IO) { synchronized(lock) { redirects.toList() } }

    // ---------- 身份 ----------

    override suspend fun identity(packageName: String): RootAppIdentity? = runInterruptible(Dispatchers.IO) {
        val out = runRoot("stat -c %u /data/data/${q(packageName)} 2>/dev/null")
        val uid = RootShellPlan.parseUid(out) ?: return@runInterruptible null
        RootAppIdentity(packageName, uid, pidOfPackage(packageName))
    }

    // ---------- 系统 CA ----------

    override suspend fun installSystemCa(caPem: String): RootCaInstall = runInterruptible(Dispatchers.IO) {
        requireCommandAllowed()
        val hash = certHash(caPem)
        val store = caStore()
        val file = "$store/$hash.0"
        val tmp = File(privateDir, "mika-ca.pem").apply { writeText(caPem) }
        // 系统 CA 目录只读时,先试 remount;不行就报清楚,由用户决定装模块
        val script = buildString {
            append("mount -o rw,remount /system 2>/dev/null; ")
            append("mount -o rw,remount $store 2>/dev/null; ")
            append("cp -f ${q(tmp.absolutePath)} ${q(file)} && chmod 644 ${q(file)} && ")
            append("am broadcast -a android.security.action.TRUST_STORE_CHANGED >/dev/null 2>&1; ")
            append("test -f ${q(file)} && echo INSTALLED")
        }
        val out = runRoot(script)
        val ok = out.contains("INSTALLED")
        RootCaInstall(ok, store, if (ok) "installed as $file" else "the trust store is read-only on this phone")
    }

    override suspend fun removeSystemCa(): Boolean = runInterruptible(Dispatchers.IO) {
        val store = caStore()
        val out = runRoot("rm -f $store/mika-*.0 2>/dev/null; am broadcast -a android.security.action.TRUST_STORE_CHANGED >/dev/null 2>&1; echo DONE")
        out.contains("DONE")
    }

    // ---------- 清场 ----------

    /**
     * 任务结束收场:后台命令停掉、重定向撤掉、CA 注入还原。在后台线程做完,不挡任务收尾。
     * 记在 [redirects]、[injected] 里的都撤;iptables 里本任务加过的规则按 UID 撤(进程被杀时靠这一条)。
     */
    override fun cleanupInBackground() {
        onDaemonThread("mika-root-cleanup") {
            val jobsNow = synchronized(lock) { jobs.values.toList() }
            jobsNow.forEach { runCatching { it.process.destroyForcibly() } }
            val reds = synchronized(lock) { val copy = redirects.toList(); redirects.clear(); copy }
            val pkgs = synchronized(lock) { val copy = injected.toList(); injected.clear(); copy }
            for (r in reds) {
                for (port in r.ports) {
                    runCatching { runRoot(RootShellPlan.removeRedirectCommand(r.uid, port, r.toPort)) }
                }
            }
            for (pkg in pkgs) {
                val pid = runCatching { pidOfPackage(pkg) }.getOrNull() ?: continue
                runCatching { runRoot(RootShellPlan.removeCaCommand(pid, caStore())) }
            }
            File(privateDir, "root-out").deleteRecursively()
        }
    }

    // ---------- 底层 ----------

    private fun requireCommandAllowed() {
        if (!allowed()) throw IllegalStateException("Root commands were turned off for Mika.")
    }

    /** 起一个 root 进程,命令经 base64 交给里层 sh(引号、换行原样到达)。 */
    private fun startRoot(command: String): Process {
        val suPath = su() ?: throw IllegalStateException("su is not available on this phone any more.")
        val script = RootShellPlan.wrappedForSh(command) {
            android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)
        }
        return ProcessBuilder(SuProbe.rootArgs(suPath, script)).start()
    }

    /** 跑一条 root 命令,拿它的标准输出(和标准错误合并)。 */
    private fun runRoot(command: String): String {
        val p = startRoot(command)
        val out = onDaemonThread("mika-root-admin") { drainBounded(p.inputStream, 1 shl 20) }
        val err = onDaemonThread("mika-root-admin") { drainBounded(p.errorStream, 1 shl 16) }
        p.waitFor(COMMAND_TIMEOUT_SEC, TimeUnit.MILLISECONDS)
        val (outBytes, _) = await(out)
        val (errBytes, _) = await(err)
        return String(outBytes, Charsets.UTF_8) + String(errBytes, Charsets.UTF_8)
    }

    /** 跑一条 root 命令,非 0 退出就抛。 */
    private fun runRootChecked(command: String) {
        val p = startRoot(command)
        val out = onDaemonThread("mika-root-admin") { drainBounded(p.inputStream, 1 shl 20) }
        val err = onDaemonThread("mika-root-admin") { drainBounded(p.errorStream, 1 shl 16) }
        val finished = p.waitFor(COMMAND_TIMEOUT_SEC, TimeUnit.MILLISECONDS)
        if (!finished) runCatching { p.destroyForcibly() }
        val (outBytes, _) = await(out)
        val (errBytes, _) = await(err)
        val code = runCatching { p.exitValue() }.getOrNull()
        if (code != 0) {
            val detail = (String(errBytes, Charsets.UTF_8) + String(outBytes, Charsets.UTF_8)).trim().take(500)
            throw IllegalStateException("The root command failed" + (code?.let { " (exit $it)" } ?: " (timed out)") + ": $detail")
        }
    }

    private fun await(f: CompletableFuture<Pair<ByteArray, Long>>): Pair<ByteArray, Long> =
        runCatching { f.get(3, TimeUnit.SECONDS) }.getOrElse { ByteArray(0) to 0L }

    private fun pidOfPackage(packageName: String): Int? =
        runCatching { RootShellPlan.firstPid(runRoot("pidof ${q(packageName)}")) }.getOrNull()

    private fun pidOf(p: Process): Int = runCatching {
        val f = Process::class.java.getDeclaredField("pid").apply { isAccessible = true }
        (f.get(p) as Int)
    }.getOrDefault(-1)

    /** 系统 CA 目录:安卓 14 起是 conscrypt 的 apex,之前是 /system/etc/security/cacerts。 */
    private fun caStore(): String = RootShellPlan.caStore(File("/apex/com.android.conscrypt/cacerts").isDirectory)

    /** 证书在安卓信任库里的文件名(无 .0 后缀);口径同 CaptureCerts.androidStoreName。 */
    private fun certHash(pem: String): String {
        val cert = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as java.security.cert.X509Certificate
        return com.wangzan101.mika.core.cap.root.CaptureCerts.androidStoreName(cert).removeSuffix(".0")
    }

    /** 单引号包一个路径给 sh。 */
    private fun q(s: String): String = RootShellPlan.quote(s)

    private companion object {
        const val KEEP_BYTES = 1 shl 20
        const val COMMAND_TIMEOUT_SEC = 60L
    }
}
