package com.wangzan101.mika.voice.kws

import android.content.Context
import com.wangzan101.mika.voice.ondevice.InstalledVoicePack
import com.wangzan101.mika.voice.ondevice.VoicePackEntry
import com.wangzan101.mika.voice.ondevice.VoicePackFile
import com.wangzan101.mika.voice.ondevice.VoicePackLicense
import java.io.File

/**
 * 内置 KWS 模型从 assets 解到 filesDir,返回 [InstalledVoicePack] 交给 SherpaKws。
 *
 * 不用在线语音包下载:KWS 模型只有 4.6MB,内置进 APK 开箱即用,不依赖 release 附件或网络。
 * 解包只做一次,按文件大小判断;文件损坏时删掉重解。
 */
internal object KwsAssets {
    private const val ASSET_DIR = "kws"
    private const val TARGET_DIR = "kws-model"
    private val NAMES = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt", "keywords.txt")
    private val ROLES = listOf("encoder", "decoder", "joiner", "tokens", "keywords")

    /** 包条目只是给 InstalledVoicePack 一个壳;文件真实路径在 [dir]。 */
    private val entry = VoicePackEntry(
        id = "kws-builtin",
        version = 1,
        backend = "sherpa-onnx",
        family = "kws_zipformer",
        displayName = "唤醒词模型",
        languages = listOf("zh"),
        recommendedFor = emptyList(),
        files = NAMES.zip(ROLES).map { (name, role) ->
            VoicePackFile(name = name, role = role, size = 0, sha256 = "")
        },
        license = VoicePackLicense("Apache-2.0", "LICENSE", "k2-fsa/sherpa-onnx"),
        upstream = "",
    )

    /** 解包并返回可直接加载的包;失败返回 null。 */
    fun unpack(context: Context): InstalledVoicePack? {
        val dir = File(context.filesDir, TARGET_DIR)
        val allPresent = NAMES.all { n -> File(dir, n).let { it.isFile && it.length() > 0 } }
        if (!allPresent) {
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) return null
            for (name in NAMES) {
                val out = File(dir, name)
                try {
                    context.assets.open("$ASSET_DIR/$name").use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (t: Throwable) {
                    dir.deleteRecursively()
                    return null
                }
            }
        }
        return InstalledVoicePack(entry, dir)
    }
}
