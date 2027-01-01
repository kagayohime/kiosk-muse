package jp.nuits.echomuse.wakeword

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Custom wake word 「夜寶」 via sherpa-onnx keyword spotting
 *  (zh-en zipformer KWS, chunk-16, int8 encoder/joiner).
 *  Model files live in assets/kws-model/ and are fetched by CI
 *  from the official k2-fsa/sherpa-onnx release (not in git);
 *  keywords.txt is tracked in git:
 *      y è b ǎo :1.5 #0.25 @夜寶
 *  Tune boosting (:) up / threshold (#) down if it misses,
 *  reverse if it false-triggers. */
class YebaoKwsDetector private constructor(
    private val spotter: KeywordSpotter,
    private var stream: OnlineStream,
) {
    companion object {
        private const val TAG = "YebaoKws"
        private const val MODEL_DIR = "kws-model"
        private const val ENCODER =
            "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
        private const val DECODER =
            "decoder-epoch-13-avg-2-chunk-16-left-64.onnx"
        private const val JOINER =
            "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"

        /** Null when the model assets are missing (e.g. a local
         *  build without the CI fetch step) or loading fails;
         *  callers fall back to the Hey Muse engine. */
        fun create(context: Context?): YebaoKwsDetector? {
            val ctx = context?.applicationContext ?: return null
            return try {
                val assets = ctx.assets.list(MODEL_DIR)?.toSet() ?: emptySet()
                val needed = setOf(ENCODER, DECODER, JOINER, "tokens.txt", "keywords.txt")
                if (!assets.containsAll(needed)) {
                    Log.w(TAG, "model assets missing: have=$assets")
                    return null
                }
                val config = KeywordSpotterConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = "$MODEL_DIR/$ENCODER",
                            decoder = "$MODEL_DIR/$DECODER",
                            joiner = "$MODEL_DIR/$JOINER",
                        ),
                        tokens = "$MODEL_DIR/tokens.txt",
                        numThreads = 1,
                        debug = false,
                        provider = "cpu",
                        modelType = "zipformer2",
                    ),
                    maxActivePaths = 4,
                    keywordsFile = "$MODEL_DIR/keywords.txt",
                    keywordsScore = 1.5f,
                    keywordsThreshold = 0.25f,
                    numTrailingBlanks = 2,
                )
                val spotter = KeywordSpotter(assetManager = ctx.assets, config = config)
                YebaoKwsDetector(spotter, spotter.createStream())
            } catch (t: Throwable) {
                Log.w(TAG, "create failed", t)
                null
            }
        }
    }

    /** Feed 16 kHz PCM16 samples; true when 「夜寶」 is spotted. */
    @Synchronized
    fun feed16kShorts(frame: ShortArray, count: Int): Boolean {
        val samples = FloatArray(count) { frame[it] / 32768.0f }
        return feed16k(samples)
    }

    /** Feed 24 kHz PCM16 (Kiosk audio loop), downsampled 3:2. */
    @Synchronized
    fun feed24k(frame: ShortArray, count: Int): Boolean {
        val outCount = count * 2 / 3
        val samples = FloatArray(outCount)
        for (i in 0 until outCount) {
            // Linear interpolation at position i * 1.5
            val pos = i * 3
            val idx = pos / 2
            val frac = (pos % 2) * 0.5f
            val a = frame[idx].toFloat()
            val b = if (idx + 1 < count) frame[idx + 1].toFloat() else a
            samples[i] = (a + (b - a) * frac) / 32768.0f
        }
        return feed16k(samples)
    }

    private fun feed16k(samples: FloatArray): Boolean {
        stream.acceptWaveform(samples, 16000)
        var woke = false
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val result = spotter.getResult(stream)
            if (result.keyword.isNotEmpty()) {
                Log.i(TAG, "spotted: ${result.keyword}")
                woke = true
                spotter.reset(stream)
            }
        }
        return woke
    }

    @Synchronized
    fun reset() {
        try {
            spotter.reset(stream)
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun close() {
        try {
            spotter.release()
        } catch (_: Throwable) {
        }
    }
}
