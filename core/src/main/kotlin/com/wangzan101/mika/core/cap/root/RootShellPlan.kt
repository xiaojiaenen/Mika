package com.wangzan101.mika.core.cap.root

/**
 * root 侧那些纯字符串的拼装:iptables 规则、路径转义、命名空间挂载命令、CA 目录。
 * 抽出来是为了能单测——这些字符串错一个引号,真机上就是「命令没效果」这种最难查的错。
 */
object RootShellPlan {
    /** 单引号包一个路径给 sh 用;路径里的单引号按 sh 的写法转义。 */
    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 把一条命令编成经 su 交给里层 sh 的写法:先 base64,在 root 的 sh 里解开,引号和换行原样到达。 */
    fun wrappedForSh(command: String, encode: (ByteArray) -> String): String {
        val b64 = encode(command.toByteArray(Charsets.UTF_8))
        return "c=\"\$(echo $b64 | base64 -d)\"; exec /system/bin/sh -c \"\$c\""
    }

    /** 按 UID 把某个端口的 TCP 流量重定向到本地端口的一条 iptables 规则(不含 `-A OUTPUT`/`-D OUTPUT`)。 */
    fun redirectRuleSpec(uid: Int, port: Int, toPort: Int): String =
        "-m owner --uid-owner $uid -p tcp --dport $port -j REDIRECT --to-ports $toPort"

    /** 加一条重定向(先删再加,免得同一条叠两遍)。 */
    fun addRedirectCommand(uid: Int, port: Int, toPort: Int): String {
        val spec = redirectRuleSpec(uid, port, toPort)
        return "iptables -t nat -D OUTPUT $spec 2>/dev/null; iptables -t nat -A OUTPUT $spec"
    }

    /** 删一条重定向。 */
    fun removeRedirectCommand(uid: Int, port: Int, toPort: Int): String =
        "iptables -t nat -D OUTPUT ${redirectRuleSpec(uid, port, toPort)} 2>/dev/null"

    /** 进 [pid] 的挂载命名空间把 [caDir] bind 到 [store],并回报是否挂上了。 */
    fun injectCaCommand(pid: Int, caDir: String, store: String): String =
        "nsenter -t $pid -m -- /system/bin/mount --bind ${quote(caDir)} ${quote(store)} && " +
            "nsenter -t $pid -m -- /system/bin/mountpoint -q ${quote(store)}"

    /** 撤掉 [pid] 命名空间里的 CA 挂载。 */
    fun removeCaCommand(pid: Int, store: String): String =
        "nsenter -t $pid -m -- /system/bin/umount ${quote(store)}"

    /** 从 `pidof <包名>` 的输出里取第一个进程号;没有为 null。 */
    fun firstPid(pidofOutput: String): Int? =
        pidofOutput.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()

    /** 按包名找它的数据目录 uid:`stat -c %u /data/data/<pkg>` 的输出。 */
    fun parseUid(statOutput: String): Int? = statOutput.trim().toIntOrNull()

    /** 系统 CA 目录:安卓 14 起是 conscrypt 的 apex,之前是 /system/etc/security/cacerts。 */
    fun caStore(hasApex: Boolean): String =
        if (hasApex) "/apex/com.android.conscrypt/cacerts" else "/system/etc/security/cacerts"
}
