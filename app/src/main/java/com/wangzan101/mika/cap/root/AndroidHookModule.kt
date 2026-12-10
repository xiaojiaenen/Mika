package com.wangzan101.mika.cap.root

import com.wangzan101.mika.core.cap.root.HookModulePort
import com.wangzan101.mika.core.cap.root.HookModuleStatus
import com.wangzan101.mika.core.cap.root.RootAdminPort
import com.wangzan101.mika.core.cap.root.RootShellPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 给 Mika Hook 模块推配置。
 *
 * 通道是**目标 App 私有目录里的一个 JSON**:模块就跑在那个 App 的进程里,天然读得到;
 * Mika 有 root,直接用 `RootAdmin` 把文件写进去。不走框架的 RemotePreferences——
 * 那个通道是"模块读、框架供",普通 App 写不进去。
 *
 * 写进去的字段和模块那边 `HookConfig` 一一对应,两边只靠这个格式对齐。
 */
class AndroidHookModule(
    private val admin: RootAdminPort,
    /** 跑单条 root 命令(查路径、chown);admin 只管后台命令和文件,不留命令入口。 */
    private val shell: suspend (String) -> String,
    private val cacheDir: File,
) : HookModulePort {

    override suspend fun status(packageName: String): HookModuleStatus = withContext(Dispatchers.IO) {
        // 模块装没装:看它的 APK 在不在。root 下能查所有 App 的安装位置
        val installed = runCatching {
            shell("pm path $MODULE_PACKAGE 2>/dev/null").let { it.isNotBlank() && it.contains("package:") }
        }.getOrDefault(false)
        if (!installed) {
            return@withContext HookModuleStatus(
                installed = false, enabled = false, scoped = null,
                detail = "Mika Hook is not installed. Certificate-pinned apps cannot be captured without it.",
            )
        }
        // 有没有被勾进作用域:模块加载后会在目标进程里留痕,查目标 App 的日志最准;
        // 这里只确认"装着",作用域要用户自己勾
        HookModuleStatus(
            installed = true, enabled = true, scoped = null,
            detail = "Mika Hook is installed. Pick $packageName in LSPosed's scope, then restart that app.",
        )
    }

    override suspend fun configure(
        packageName: String,
        trust: Boolean,
        caPem: String,
        logCrypto: Boolean,
        session: String,
    ) = withContext(Dispatchers.IO) {
        val json = JSONObject().apply {
            put("trust", trust)
            put("logCrypto", logCrypto)
            put("caPem", caPem)
            put("session", session)
        }.toString()
        // 先写到自己能读的地方,再由 root 复制进目标 App 的私有目录并 chown 给它——
        // 属主不对的话,那个 App 读不到,会静默回落到"全关"
        val staged = File(cacheDir, "mika-hook.json").apply {
            parentFile?.mkdirs()
            writeText(json)
        }
        val target = "/data/user/0/$packageName/files/mika-hook.json"
        admin.importFile(staged.absolutePath, target)
        // 属主和目录一致,App 才读得到(否则 root 属主的文件它打不开)
        val owner = shell("stat -c '%U:%G' ${RootShellPlan.quote("/data/user/0/$packageName/files")} 2>/dev/null")
            .trim().takeIf { it.contains(':') }
        if (owner != null) {
            shell("chown ${RootShellPlan.quote(owner)} ${RootShellPlan.quote(target)} 2>/dev/null; " +
                "chmod 600 ${RootShellPlan.quote(target)}")
        }
        staged.delete()
        Unit
    }

    override suspend fun clear(packageName: String) = withContext(Dispatchers.IO) {
        shell("rm -f ${RootShellPlan.quote("/data/user/0/$packageName/files/mika-hook.json")} 2>/dev/null")
        Unit
    }

    companion object {
        /** 模块的包名,和 `modules/mika-hook` 的 applicationId 一致。 */
        const val MODULE_PACKAGE = "com.wangzan101.mika.hook"
    }
}
