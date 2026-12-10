package com.wangzan101.mika.core.cap.root

/**
 * 给 Mika Hook 模块推配置的通道。
 *
 * 分工:Mika 从外面抓包(引流、解密、记录、改包);模块跑在目标 App 里,只做两件从外面做不到的事——
 * 让 App 接受 Mika 的证书(含证书固定)、把 App 自己那层加解密的明文记下来。
 *
 * 这条通道就是两边唯一的联系:Mika 开始抓包时把「要不要信任、证书是什么、会话号」推过去,
 * 停的时候推一份「都不要」。模块读不到就什么都不做,所以 Mika 不在、模块没装都不影响 App 正常运行。
 */
interface HookModulePort {
    /** 模块装没装、有没有在目标 App 里被 LSPosed 加载过。 */
    suspend fun status(packageName: String): HookModuleStatus

    /**
     * 推一份配置给目标 App 的模块。下次那个 App 启动(或 Mika 触发重载)时生效。
     *
     * [trust] 为 true 时 [caPem] 必须给:Mika 的根证书 PEM,模块拿它判断哪些证书是自己人签的。
     * [session] 每次开始抓包换一个新值,模块据此知道该重装证书。
     */
    suspend fun configure(packageName: String, trust: Boolean, caPem: String, logCrypto: Boolean, session: String)

    /** 把目标 App 的模块配置清空(抓包结束)。 */
    suspend fun clear(packageName: String)
}

/** 模块在这台手机上的状态。 */
data class HookModuleStatus(
    /** 模块 APK 装了没有。 */
    val installed: Boolean,
    /** 有没有被 LSPosed 启用(读得到模块的包信息就算启用)。 */
    val enabled: Boolean,
    /** 目标 App 有没有被勾进模块的作用域;null 表示查不出来(没有 root 或框架不给读)。 */
    val scoped: Boolean?,
    /** 给模型看的一句话。 */
    val detail: String,
)

/**
 * 抓包时怎么用模块:Mika 按这个决定「证书靠 bind mount 还是靠模块」。
 *
 * - [BindMount]:把根证书 bind 进目标 App 的信任库(默认;不需要模块)
 * - [Module]:推配置给模块,由它接管校验(证书固定的 App 只有这条路)
 */
enum class TrustStrategy { BindMount, Module }

/** 按模块状态和 App 的特点挑一条路。 */
object TrustStrategyPick {
    /**
     * 证书固定很强的包(微信、支付宝、银行)bind mount 不管用,必须走模块;
     * 其余优先 bind mount——它不需要用户额外装东西。
     */
    fun of(packageName: String, module: HookModuleStatus?): TrustStrategy {
        val moduleUsable = module != null && module.installed && module.enabled && module.scoped != false
        return if (isProtected(packageName)) {
            if (moduleUsable) TrustStrategy.Module else TrustStrategy.BindMount
        } else {
            // 普通 App:bind mount 就够;模块在场时也用它,能顺带记明文
            TrustStrategy.BindMount
        }
    }
}
