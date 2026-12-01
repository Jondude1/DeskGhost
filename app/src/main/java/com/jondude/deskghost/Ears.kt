package com.jondude.deskghost

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.math.sqrt

/**
 * One mic, two jobs. The "Atlas" keyword spotter (sherpa-onnx, on the phone) runs on the audio, and the
 * same 100 ms blocks give the room's loudness to [SoundSense]. Only the level is used; no audio is kept
 * or sent anywhere. On a wake it lets go of the mic so speech recognition can have it, then waits for [resume].
 */
class Ears(private val ctx: Context, private val onLevel: (Double) -> Unit, private val onWake: () -> Unit,
           private val onSnaps: (Int) -> Unit = {}) {
    private val snaps = SnapDetector()
    private var clock = 0L
    @Volatile var status = "starting"; private set
    @Volatile private var running = false
    @Volatile private var paused = false
    private var thread: Thread? = null
    private var spotter: KeywordSpotter? = null
    @Volatile private var gain = 1.0

    companion object {
        /** Speech level the spotter hears best at (16-bit RMS). */
        const val TARGET_RMS = 3500.0
        /** Never amplify more than this, so room hiss doesn't become words. */
        const val MAX_GAIN = 6.0
    }

    fun start() {
        if (running) return
        running = true; paused = false
        thread = Thread({ loop() }, "deskghost-ears").also { it.isDaemon = true; it.start() }
    }

    fun stop() { running = false; thread?.interrupt(); thread = null; status = "off" }
    fun resume() { paused = false }
    /** Let go of the mic (for a question it asks on its own); resume() takes it back. */
    fun pause() { paused = true }

    private fun spotter(): KeywordSpotter? = spotter ?: try {
        KeywordSpotter(
            ctx.assets,
            KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "kws/encoder.int8.onnx", decoder = "kws/decoder.int8.onnx", joiner = "kws/joiner.int8.onnx"
                    ),
                    tokens = "kws/tokens.txt", numThreads = 1, modelType = "zipformer2"
                ),
                keywordsFile = "kws/keywords.txt", keywordsScore = 2.0f, keywordsThreshold = 0.06f, numTrailingBlanks = 1
            )
        ).also { spotter = it }
    } catch (e: Throwable) {
        status = "wake word unavailable: ${e.message}"
        null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        while (running) {
            if (paused) { nap(200); continue }
            val kws = spotter() ?: run { nap(10_000); null } ?: continue
            val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 3200) * 2)
            } catch (_: Exception) { null }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release(); status = "mic busy"; nap(3000); continue
            }
            val stream = kws.createStream()
            val buf = ShortArray(1600)
            var heard = false
            try {
                rec.startRecording()
                status = "listening"
                while (running && !paused && !heard) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) { nap(50); continue }
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                    val rms = sqrt(sum / n)
                    onLevel(rms)
                    // Snaps: two start listening like "Atlas"; one and three are handled by the app.
                    var f = 0
                    while (f + 160 <= n) {
                        var es = 0.0; var ds = 0.0
                        for (i in f until f + 160) {
                            val x = buf[i].toDouble(); es += x * x
                            if (i > f) { val d = x - buf[i - 1]; ds += d * d }
                        }
                        val e = es / 160
                        val hf = if (es > 0) (ds / (4 * es)).coerceIn(0.0, 1.0) else 0.0
                        clock += 10
                        when (val k = snaps.feed(e, hf, clock)) {
                            2 -> heard = true
                            1, 3 -> onSnaps(k)
                        }
                        f += 160
                    }
                    if (heard) break
                    // Automatic gain: the mic sits muffled at the top of the box, so lift quiet speech toward a
                    // steady level before the spotter hears it. Gain moves slowly and never clips.
                    if (rms > 30) {
                        val want = (TARGET_RMS / rms).coerceIn(1.0, MAX_GAIN)
                        gain += (want - gain) * (if (want < gain) 0.5 else 0.05)
                    }
                    var peak = 1.0
                    for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i].toDouble()))
                    val g = minOf(gain, 32000.0 / peak).toFloat()
                    stream.acceptWaveform(FloatArray(n) { buf[it] * g / 32768f }, 16000)
                    while (kws.isReady(stream)) {
                        kws.decode(stream)
                        if (kws.getResult(stream).keyword.isNotBlank()) { kws.reset(stream); heard = true }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
                stream.release()
            }
            if (heard) { paused = true; status = "woke"; onWake() }
        }
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) {} }
}
