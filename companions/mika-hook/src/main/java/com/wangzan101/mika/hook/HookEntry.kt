package com.wangzan101.mika.hook

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Method
import java.security.cert.X509Certificate

/**
 * 模块入口。由 LSPosed 在每个被勾选的进程里加载一次。
 *
 * 只做两件事,都由 Mika 经跨进程配置指挥:
 *  1. **信任 Mika 的证书**:换掉 `SSLContext` 的 TrustManager,并放行 OkHttp 的证书固定检查。
 *     这是 Mika 从外部抓 HTTPS 的前提——App 不认 Mika 现签的证书,连接就建不起来。
 *  2. **记应用层明文**:hook `Cipher` / `Mac` / `MessageDigest` 的入参与返回值。
 *     Mika 从外部只看得见 TLS,看不见 App 自己那层加解密;这一层只有进程内能看到。
 *
 * 模块**不抓包**。引流、记录、改包都在 Mika 侧(`root_capture_*`)。这里只负责让 App 配合。
 */
class HookEntry : XposedModule() {

    /** 这次的配置。Mika 改配置时经跨进程通道推新的,这里每次用前重读。 */
    @Volatile private var config: HookConfig = HookConfig()

    /** 装过的 hook,配置变了要能撤掉。 */
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    /** 当前生效的会话编号:换了说明 Mika 重新开始抓包,证书要重装。 */
    @Volatile private var appliedSession: String = ""

    /** system_server 里的电源键接管;只在系统进程装一次。 */
    @Volatile private var systemHooks: SystemServerHooks? = null

    /** 小布记忆进程里的只读查询桥;与小布自身的抓包配置无关,独立安装。 */
    @Volatile private var memoryHooks: MemoryHooks? = null

    /** 这次会话的根证书;null 表示 Mika 还没配好,那时不接管校验。 */
    @Volatile private var ca: X509Certificate? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        say(Log.INFO, "loaded in ${param.processName}")    }

    /**
     * 系统进程启动:装电源键接管。
     *
     * 这是「替代小布」的入口补丁——ColorOS 长按电源键是一条 system_server 内的固定消息,直接拉小布;
     * 优先让 Mika 作为默认数字助理接管,默认助理被 ROM 锁死时才在这里拦下那条消息交还给 Mika。
     * 找不到目标或多候选时失败开放,分发失败立即回退小布原逻辑。
     */
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        val hooks = SystemServerHooks(this) { msg -> say(Log.INFO, msg) }
        systemHooks = hooks
        runCatching { hooks.install(param.classLoader) }.onFailure {
            say(Log.WARN, "system_server hook install failed: ${it.javaClass.simpleName}")
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        // 只处理第一个包:子进程(:push、:sandbox)里重复装一遍没有意义,还会多一份日志
        if (!param.isFirstPackage) return

        // 小布记忆:无论抓包配置如何都装只读查询桥。这是 Mika 读小布记忆的唯一通路。
        if (param.packageName == AIMEMORY_PACKAGE) {
            val hooks = MemoryHooks(this) { msg -> say(Log.INFO, msg) }
            memoryHooks = hooks
            runCatching { hooks.install(param.classLoader) }.onFailure {
                say(Log.WARN, "memory hook install failed: ${it.javaClass.simpleName}")
            }
            return
        }
        refresh(param.packageName, param.classLoader)
    }

    /**
     * 重读配置并按它装/撤 hook。Mika 开始或停止抓包时调用一次。
     *
     * 幂等:同样的配置重复调用不会重复装。
     */
    @Synchronized
    fun refresh(pkg: String, loader: ClassLoader) {
        val next = readConfig(pkg)
        if (next == config && next.session == appliedSession) return
        config = next
        appliedSession = next.session

        uninstall()
        ca = next.caPem.takeIf { it.isNotBlank() }?.let { parseCertificate(it) }
        if (next.idle) {
            say(Log.INFO, "$pkg: nothing to do (Mika is not capturing)")
            return
        }
        if (next.canTrust) {
            if (ca == null) {
                say(Log.WARN, "$pkg: Mika's certificate is not valid PEM, not taking over trust")
            } else {
                installTrustOverride(pkg, loader)
            }
        }
        if (next.logCrypto) installCryptoLog(pkg, loader)
        say(Log.INFO, "$pkg: session=${next.session} trust=${next.canTrust && ca != null} crypto=${next.logCrypto}")
    }

    /** 撤掉这一轮装的所有 hook。 */
    @Synchronized
    fun uninstall() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    // ---------- 信任 Mika 的证书 ----------

    /**
     * 让 App 接受 Mika 现签的证书。分三层,任何一层都可能是 App 真正在用的那道关:
     *
     * 1. **换 TrustManager**:hook `SSLContext.init`,把它收到的 TrustManager 换成一个全放行的。
     *    这是系统默认校验(Conscrypt)走的路,覆盖大多数 App。
     * 2. **放行 Conscrypt 的链校验**:`TrustManagerImpl.checkTrustedRecursive` 直接返回空列表
     *    (表示"链是好的"),挡住那些自己 new 了 TrustManagerImpl 的 App。
     * 3. **放行 OkHttp 的证书固定**:`CertificatePinner.check` 空实现。证书固定是另一套机制,
     *    换 TrustManager 拦不住它——这正是大多数"关证书校验"配方失效的原因。
     *
     * 三层都只在 Mika 配了证书时装;Mika 停抓包,配置变成不信任,校验恢复原样。
     */
    private fun installTrustOverride(pkg: String, loader: ClassLoader) {
        // 1. SSLContext.init(KeyManager[], TrustManager[], SecureRandom)
        val sslContext = runCatching { Class.forName("javax.net.ssl.SSLContext", false, loader) }.getOrNull()
        sslContext?.declaredMethods
            ?.firstOrNull { it.name == "init" && it.parameterCount == 3 }
            ?.let { m ->
                runCatching {
                    hook(m).setId("mika-trust-init").intercept { chain ->
                        val args = chain.args.toMutableList()
                        // 第二个参数是 TrustManager[]:换成全放行的
                        args[1] = arrayOf<Any>(PermissiveTrustManager())
                        chain.proceed(args.toTypedArray())
                    }.also { handles += it }
                }
            }

        // 2. Conscrypt 的链校验
        runCatching {
            val cls = Class.forName("com.android.org.conscrypt.TrustManagerImpl", false, loader)
            cls.declaredMethods.filter { it.name == "checkTrustedRecursive" }.forEach { m ->
                hook(m).setId("mika-trust-conscrypt").intercept { _ -> emptyList<X509Certificate>() }
                    .also { handles += it }
            }
        }

        // 3. OkHttp 的证书固定
        runCatching {
            val cls = Class.forName("okhttp3.CertificatePinner", false, loader)
            cls.declaredMethods.filter { it.name == "check" }.forEach { m ->
                hook(m).setId("mika-trust-pinner-${m.parameterCount}").intercept { _ -> null }
                    .also { handles += it }
            }
        }

        say(Log.INFO, "$pkg: taking over certificate trust")
    }

    /** 什么都放行的 TrustManager:只在 Mika 抓包期间装进 App。 */
    private class PermissiveTrustManager : javax.net.ssl.X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // ---------- 记应用层明文 ----------

    /**
     * hook 加解密方法的入参和返回值。
     *
     * 只记到 logcat(前缀 `MikaHook`),Mika 用 `root_job_output` 读它。不写文件:目标 App 的私有目录
     * 我们不一定有权限,而且写文件会留下痕迹。
     */
    private fun installCryptoLog(pkg: String, loader: ClassLoader) {
        for (spec in CRYPTO_TARGETS) {
            val cls = runCatching { Class.forName(spec.className, false, loader) }.getOrNull() ?: continue
            for (methodName in spec.methods) {
                // 同一个方法有多个重载,全挂上
                cls.declaredMethods.filter { it.name == methodName }.forEach { m ->
                    runCatching {
                        hook(m).setId("mika-crypto-${spec.tag}-$methodName-${m.parameterCount}").intercept { chain ->
                            val result = chain.proceed()
                            runCatching { logCryptoCall(spec.tag, m, chain.args, result) }
                            result
                        }.also { handles += it }
                    }
                }
            }
        }
        say(Log.INFO, "$pkg: logging crypto plaintext")
    }

    /** 记一次加解密调用。参数和返回值都按"能读懂的文本"给,二进制转 hex。 */
    private fun logCryptoCall(tag: String, m: Method, args: List<Any?>, result: Any?) {
        val line = CryptoText.describe(tag, m.name, args, result)
        say(Log.INFO, line)
    }

    // ---------- 配置 ----------

    /**
     * 读 Mika 写进来的配置。
     *
     * 位置是目标 App 自己的 `files/mika-hook.json`——模块就跑在这个进程里,天然读得到;
     * Mika 那边用 root 写(见 `AndroidHookModule`)。
     * 文件不在、读不了、内容坏了,一律按"全关"处理:模块宁可不干活,也不能乱接管。
     */
    private fun readConfig(pkg: String): HookConfig = runCatching {
        // 目标 App 的私有目录:模块进程里 /data/user/0/<pkg>/files 就是自己的 filesDir
        val f = java.io.File("/data/user/0/$pkg/files/${HookConfig.FILE}")
        if (!f.isFile) return@runCatching HookConfig()
        HookConfig.parse(f.readText())
    }.getOrElse {
        say(Log.WARN, "cannot read Mika's settings: ${it.message}")
        HookConfig()
    }

    private fun parseCertificate(pem: String): X509Certificate? = CryptoText.parsePem(pem)

    /** 同时写 LSPosed 日志和 logcat:Mika 用 root 读 logcat,不依赖框架日志。 */
    private fun say(priority: Int, msg: String) {
        runCatching { log(priority, LOG_TAG, msg) }
        runCatching { Log.println(priority, LOG_TAG, msg) }
    }

    private companion object {
        const val LOG_TAG = "MikaHook"
        const val AIMEMORY_PACKAGE = "com.oplus.aimemory"

        /** 要记明文的类和方法。 */
        val CRYPTO_TARGETS = listOf(
            CryptoTarget("Cipher", "javax.crypto.Cipher", listOf("doFinal", "update", "init")),
            CryptoTarget("Mac", "javax.crypto.Mac", listOf("doFinal", "update")),
            CryptoTarget("Digest", "java.security.MessageDigest", listOf("digest", "update")),
            CryptoTarget("Signature", "java.security.Signature", listOf("sign", "verify", "update")),
            CryptoTarget("B64", "android.util.Base64", listOf("encode", "decode")),
        )
    }

    private class CryptoTarget(val tag: String, val className: String, val methods: List<String>)
}
