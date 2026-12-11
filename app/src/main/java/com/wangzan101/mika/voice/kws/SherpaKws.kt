package com.wangzan101.mika.voice.kws

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.wangzan101.mika.voice.Wav
import com.wangzan101.mika.voice.ondevice.InstalledVoicePack
import com.wangzan101.mika.voice.ondevice.SherpaOnnxBackend
import java.io.File

/**
 * 本地唤醒词检测:常驻的 sherpa KeywordSpotter。
 *
 * 模型是 WenetSpeech 3.3M KWS(zipformer2 transducer),token 用 ppinyin。
 * 边录边喂 PCM,命中唤醒词就回调 [onWake],然后立刻 reset 继续听。
 * 全本地推理,不联网、不依赖厂商 ROM。
 */
internal class SherpaKws(
    private val pack: InstalledVoicePack,
    threads: Int,
    private val onWake: (String) -> Unit,
) : AutoCloseable {

    private fun path(role: String): String = pack.file(role).path

    private val spotter: KeywordSpotter
    private val stream: OnlineStream

    init {
        // 所有必需文件都在才构造,缺一个 native 会抛,交给调用方记成模型损坏
        listOf("encoder", "decoder", "joiner", "tokens", "keywords").forEach { role ->
            val f = File(path(role))
            if (!f.isFile) throw KwsException("missing $role: ${f.path}")
        }
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = Wav.RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = path("encoder"),
                    decoder = path("decoder"),
                    joiner = path("joiner"),
                ),
                tokens = path("tokens"),
                numThreads = threads,
                provider = "cpu",
                modelType = "zipformer2",
            ),
            maxActivePaths = 4,
            keywordsFile = path("keywords"),
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
            numTrailingBlanks = 2,
        )
        spotter = try {
            KeywordSpotter(assetManager = null, config = config)
        } catch (t: Throwable) {
            throw KwsException("cannot create KeywordSpotter: ${t.message}")
        }
        stream = spotter.createStream()
    }

    /**
     * 喂一帧 PCM(16k 单声道 16-bit)。命中唤醒词时回调 [onWake] 并 reset。
     * 常驻流不要 inputFinished(),持续 accept + decode 即可。
     */
    fun accept(pcm: ShortArray) {
        if (closed) return
        stream.acceptWaveform(SherpaOnnxBackend.toFloat(pcm), Wav.RATE)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val word = spotter.getResult(stream).keyword
            if (!word.isNullOrBlank()) {
                spotter.reset(stream)
                val now = System.currentTimeMillis()
                if (now - lastWakeAt >= cooldownMs) {
                    lastWakeAt = now
                    onWake(WakeWord.readable(word))
                }
            }
        }
    }

    /** 命中后的冷却时间:助手起来后可能念出唤醒词或用户继续说话,别连续触发。 */
    private val cooldownMs = 4_000L
    @Volatile private var lastWakeAt = 0L
    @Volatile private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        runCatching { stream.release() }
        runCatching { spotter.release() }
    }
}

class KwsException(message: String, cause: Throwable? = null) : Exception(message, cause)
