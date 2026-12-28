package app.duovisium.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Cinema audio (spec decisions 22,23,24), based on Channel 3's handling
 * which Robert verdicts "fantastic... almost surround", adapted for cinema:
 *
 * Kept from Channel 3: proper centre-aware multichannel downmix in float
 * (centre 0.707 to both, surrounds 0.5, LFE dropped) and the downmix
 * limiter/normaliser (slow gated programme levelling + peak limiter, no
 * hard clipping). Dropped: TV-cabinet band-limiting and stereo narrowing.
 * Reversed: narrowing becomes widening / virtual surround. Added: subtle
 * cinema-room early reflections + short tail, headphone vs phone-speaker
 * voicing auto-switched by output route, gentle dialogue lift, loudness
 * normalisation (strength per preset; Horror leaves dynamics untouched),
 * Night layer (peak taming + dialogue lift), and clean bypass of the
 * cinema processing for Bluetooth / receiver output doing its own work
 * (downmix + limiter safety remain, so peaks still cannot clip).
 *
 * Direct path adds no samples of latency; only the room send is delayed.
 * Bypass (Cinema off / Bluetooth) leaves the downmixed signal otherwise
 * untouched. CPU is a few MFLOPS; no extra buffering beyond one buffer.
 */
enum class OutputVoicing { SPEAKER, HEADPHONE, BYPASS }

object Downmix {
    /** Stereo downmix gains by channel count, standard layout (AudioFormat
     *  carries no channel mask): 5.1 = FL FR FC LFE BL BR. */
    fun gains(channels: Int): Array<FloatArray> {
        val l = FloatArray(channels); val r = FloatArray(channels)
        when {
            channels == 1 -> { l[0] = 1f; r[0] = 1f }
            channels == 2 -> { l[0] = 1f; r[1] = 1f }
            channels >= 3 -> {
                l[0] = 1f; r[1] = 1f
                l[2] = 0.707f; r[2] = 0.707f // centre (dialogue)
                when (channels) {
                    4 -> { l[3] = 0.5f; r[3] = 0.5f }
                    5 -> { l[3] = 0.5f; r[4] = 0.5f }
                    else -> {
                        l[4] = 0.5f; r[5] = 0.5f // BL BR (3 = LFE, dropped)
                        if (channels == 7) { l[6] = 0.5f; r[6] = 0.5f }
                        else if (channels >= 8) {
                            l[6] = 0.5f; r[7] = 0.5f
                            for (c in 8 until channels) { l[c] = 0.5f; r[c] = 0.5f }
                        }
                    }
                }
            }
        }
        return arrayOf(l, r)
    }
}

/** Channel 3 downmix limiter/normaliser, ported to Kotlin. Levelling
 *  strength scales the programme gain toward target (0 = dynamics
 *  untouched, limiter only); ceiling lowers under Night. */
class CinemaLimiter(private val rate: Int) {
    private var rmsPower = 0.0
    private var rmsSeeded = false
    private var levelGain = 1f
    private var limitGain = 1f
    var limitedFrames = 0L

    fun process(buf: FloatArray, frames: Int, levelling: Float, ceiling: Float, night: Boolean = false) {
        val rmsAlpha = 1.0 - exp(-1.0 / (1.5 * rate))
        val releaseAlpha = (1.0 - exp(-1.0 / (0.120 * rate))).toFloat()
        val gatePower = 10.0.pow(-50.0 / 10.0)
        for (i in 0 until frames) {
            var l = buf[i * 2]; var r = buf[i * 2 + 1]
            if (levelling > 0f) {
                val power = (l.toDouble() * l + r.toDouble() * r) * 0.5
                if (power > gatePower) {
                    if (!rmsSeeded) { rmsPower = power; rmsSeeded = true }
                    else rmsPower += (power - rmsPower) * rmsAlpha
                    val rmsDb = 10.0 * log10(maxOf(rmsPower, 1e-12))
                    // Night: programme sits lower and levelling may not
                    // re-raise peaks the compressor just tamed (0.3.0
                    // Night was inaudible partly for this reason).
                    var wantDb = ((if (night) -27.0 else -20.0) - rmsDb) * levelling
                    wantDb = wantDb.coerceIn(-6.0, if (night) 3.0 else 9.0)
                    val curDb = 20.0 * log10(maxOf(levelGain.toDouble(), 1e-6))
                    val nextDb = when {
                        wantDb > curDb -> minOf(wantDb, curDb + 0.5 / rate)
                        else -> maxOf(wantDb, curDb - 2.0 / rate)
                    }
                    levelGain = 10.0.pow(nextDb / 20.0).toFloat()
                }
                l *= levelGain; r *= levelGain
            }
            val peak = maxOf(abs(l), abs(r))
            val target = if (peak > ceiling) ceiling / peak else 1f
            if (target < limitGain) { limitGain = target; limitedFrames++ }
            else limitGain += (target - limitGain) * releaseAlpha
            buf[i * 2] = (l * limitGain).coerceIn(-ceiling, ceiling)
            buf[i * 2 + 1] = (r * limitGain).coerceIn(-ceiling, ceiling)
        }
    }
}

/** Cinema DSP on interleaved stereo float, in place. Pure maths, tested. */
class CinemaDsp(private val rate: Int) {
    // Biquads per channel: bass shelf, presence, speaker HP / classic LP.
    private val coef = Array(3) { FloatArray(5) }
    private val state = Array(2) { Array(3) { FloatArray(4) } }
    private var coefKey = ""

    // Cinema room: decorrelated early taps + Schroeder tail (Channel 3
    // structure, larger room, subtler wet).
    private val preDelay = FloatArray(maxOf(1, (0.090f * rate).toInt()))
    private var prePos = 0
    private var earlyLpL = 0f; private var earlyLpR = 0f
    private var tailLpL = 0f; private var tailLpR = 0f
    private val combBuf = Array(2) { Array(4) { FloatArray(1) } }
    private val combPos = Array(2) { IntArray(4) }
    private val combLp = Array(2) { FloatArray(4) }
    private val combFb = FloatArray(4)
    private val apBuf = Array(2) { Array(2) { FloatArray(1) } }
    private val apPos = Array(2) { IntArray(2) }

    // Night compressor envelope.
    private var env = 0f
    private var compGain = 1f
    // Dialogue presence state (mid channel peaking).
    private var dlgCoef = FloatArray(5)
    private val dlgState = FloatArray(4)
    private var enableGain = 0f

    init {
        val combMs = floatArrayOf(37.1f, 39.7f, 42.3f, 45.9f)
        for (ch in 0..1) {
            for (i in 0..3) {
                val len = maxOf(1, ((combMs[i] + if (ch == 1) 0.83f else 0f) * 0.001f * rate).toInt())
                combBuf[ch][i] = FloatArray(len)
                combFb[i] = 10.0.pow(-3.0 * (combMs[i] * 0.001) / 0.55).toFloat() // RT60 ~0.55s
            }
            val apMs = floatArrayOf(5.3f, 1.9f)
            for (i in 0..1) {
                val len = maxOf(1, ((apMs[i] + if (ch == 1) 0.37f else 0f) * 0.001f * rate).toInt())
                apBuf[ch][i] = FloatArray(len)
            }
        }
    }

    private fun updateCoefficients(p: CinemaParams, voicing: OutputVoicing) {
        val key = "${p.bass}|${p.presence}|${p.hfRoll}|$voicing"
        if (key == coefKey) return
        coefKey = key
        lowShelf(0, 140f, 0.7f, p.bass * 5f)
        peaking(1, 3200f, 0.8f, p.presence * 4f, coef)
        when {
            voicing == OutputVoicing.SPEAKER -> highpass(2, 85f, 0.707f)
            p.hfRoll > 0f -> lowpass(2, 14000f - p.hfRoll * 6500f, 0.707f)
            else -> lowpass(2, 19000f, 0.707f)
        }
        peaking(0, 2600f, 0.9f, 3.5f, arrayOf(dlgCoef))
    }

    fun process(buf: FloatArray, frames: Int, p: CinemaParams,
                night: Boolean, voicing: OutputVoicing, enabled: Boolean) {
        val targetEnable = if (enabled && voicing != OutputVoicing.BYPASS) 1f else 0f
        if (targetEnable == 0f && enableGain <= 0.001f) { enableGain = 0f; return }
        updateCoefficients(p, voicing)
        val dialogue = (p.dialogue + if (night) 0.55f else 0f).coerceAtMost(1.35f)
        val widthGain = 1f + p.width * (if (voicing == OutputVoicing.HEADPHONE) 0.85f else 0.6f)
        val wet = p.room * 0.30f
        val earlyGain = wet * 0.55f
        val tailGain = wet * 0.85f
        val enableStep = 1f / maxOf(1f, 0.005f * rate)
        val tapL = floatArrayOf(17f, 27f, 41f, 59f)
        val tapR = floatArrayOf(21f, 33f, 47f, 67f)
        val tapG = floatArrayOf(0.30f, 0.23f, 0.16f, 0.11f)

        for (i in 0 until frames) {
            val inL = buf[i * 2]; val inR = buf[i * 2 + 1]
            var mid = (inL + inR) * 0.5f
            var side = (inL - inR) * 0.5f
            if (p.mono) side = 0f
            // Dialogue lift: presence-shaped mid, added back to centre.
            val dlg = biquad(dlgCoef, dlgState, mid)
            mid += (dlg - mid) * dialogue * 0.7f + mid * dialogue * 0.18f
            side *= widthGain
            var l = mid + side
            var r = mid - side
            // Headphone crossfeed-lite keeps widened image out of the skull.
            if (voicing == OutputVoicing.HEADPHONE) {
                val cl = l + r * 0.08f; val cr = r + l * 0.08f; l = cl; r = cr
            }
            l = biquads(0, l); r = biquads(1, r)
            // Night peak taming (Build 4a, Robert: 0.3.0 Night did
            // nothing audible): 6:1 above a low threshold, fast gain
            // tracking, no makeup gain — peaks land ~8-10 dB down while
            // dialogue (below threshold, presence-lifted) stays clear.
            if (night) {
                val peak = maxOf(abs(l), abs(r))
                val a = if (peak > env) 0.08f else 0.0015f
                env += (peak - env) * a * (44100f / rate)
                var target = 1f
                if (env > 0.07f) target = (0.07f + (env - 0.07f) / 14f) / env
                val g = if (target < compGain) 0.25f else 0.008f
                compGain += (target - compGain) * g * (44100f / rate)
                l *= compGain * 2.6f; r *= compGain * 2.6f // dialogue makeup; ceiling caps peaks
            }
            // Cinema room send (pre-delayed, decorrelated).
            preDelay[prePos] = (l + r) * 0.5f
            var eL = 0f; var eR = 0f
            for (t in 0..3) { eL += tap(tapL[t]) * tapG[t]; eR += tap(tapR[t]) * tapG[t] }
            earlyLpL += (eL - earlyLpL) * 0.22f
            earlyLpR += (eR - earlyLpR) * 0.22f
            val tailIn = tap(14f)
            tailLpL += (schroeder(0, tailIn) - tailLpL) * 0.34f
            tailLpR += (schroeder(1, tailIn) - tailLpR) * 0.34f
            prePos = (prePos + 1) % preDelay.size
            var outL = l * 0.94f + earlyLpL * earlyGain + tailLpL * tailGain
            var outR = r * 0.94f + earlyLpR * earlyGain + tailLpR * tailGain
            outL = softClip(outL); outR = softClip(outR)
            if (enableGain < targetEnable) enableGain = minOf(targetEnable, enableGain + enableStep)
            else if (enableGain > targetEnable) enableGain = maxOf(targetEnable, enableGain - enableStep)
            buf[i * 2] = inL + (outL - inL) * enableGain
            buf[i * 2 + 1] = inR + (outR - inR) * enableGain
        }
    }

    private fun tap(ms: Float): Float {
        var idx = prePos - (ms * 0.001f * rate).toInt()
        idx %= preDelay.size; if (idx < 0) idx += preDelay.size
        return preDelay[idx]
    }

    private fun schroeder(ch: Int, input: Float): Float {
        var sum = 0f
        for (i in 0..3) {
            val b = combBuf[ch][i]; val pos = combPos[ch][i]
            val out = b[pos]
            combLp[ch][i] += (out - combLp[ch][i]) * 0.28f
            b[pos] = input + combLp[ch][i] * combFb[i]
            combPos[ch][i] = (pos + 1) % b.size
            sum += out
        }
        var y = sum * 0.25f
        for (i in 0..1) {
            val b = apBuf[ch][i]; val pos = apPos[ch][i]
            val delayed = b[pos]
            val out = delayed - 0.5f * y
            b[pos] = y + 0.5f * delayed
            apPos[ch][i] = (pos + 1) % b.size
            y = out
        }
        return y
    }

    private fun biquad(c: FloatArray, st: FloatArray, x: Float): Float {
        val y = c[0] * x + c[1] * st[0] + c[2] * st[1] - c[3] * st[2] - c[4] * st[3]
        st[1] = st[0]; st[0] = x; st[3] = st[2]; st[2] = y
        return y
    }

    private fun biquads(ch: Int, x0: Float): Float {
        var x = x0
        for (s in 0..2) x = biquad(coef[s], state[ch][s], x)
        return x
    }

    private fun set(c: FloatArray, b0: Double, b1: Double, b2: Double,
                    a0: Double, a1: Double, a2: Double) {
        c[0] = (b0 / a0).toFloat(); c[1] = (b1 / a0).toFloat(); c[2] = (b2 / a0).toFloat()
        c[3] = (a1 / a0).toFloat(); c[4] = (a2 / a0).toFloat()
    }

    private fun highpass(s: Int, f: Float, q: Float) {
        val w = 2 * Math.PI * f / rate
        val alpha = kotlin.math.sin(w) / (2 * q); val cos = kotlin.math.cos(w)
        set(coef[s], (1 + cos) / 2, -(1 + cos), (1 + cos) / 2, 1 + alpha, -2 * cos, 1 - alpha)
    }

    private fun lowpass(s: Int, f: Float, q: Float) {
        val w = 2 * Math.PI * f / rate
        val alpha = kotlin.math.sin(w) / (2 * q); val cos = kotlin.math.cos(w)
        set(coef[s], (1 - cos) / 2, 1 - cos, (1 - cos) / 2, 1 + alpha, -2 * cos, 1 - alpha)
    }

    private fun peaking(s: Int, f: Float, q: Float, gainDb: Float, into: Array<FloatArray>) {
        val w = 2 * Math.PI * f / rate
        val alpha = kotlin.math.sin(w) / (2 * q); val cos = kotlin.math.cos(w)
        val a = 10.0.pow(gainDb / 40.0)
        set(into[s], 1 + alpha * a, -2 * cos, 1 - alpha * a,
            1 + alpha / a, -2 * cos, 1 - alpha / a)
    }

    private fun lowShelf(s: Int, f: Float, q: Float, gainDb: Float) {
        val w = 2 * Math.PI * f / rate
        val cos = kotlin.math.cos(w); val sin = kotlin.math.sin(w)
        val a = 10.0.pow(gainDb / 40.0)
        val alpha = sin / (2 * q)
        val sq = 2 * kotlin.math.sqrt(a) * alpha
        set(coef[s],
            a * ((a + 1) - (a - 1) * cos + sq),
            2 * a * ((a - 1) - (a + 1) * cos),
            a * ((a + 1) - (a - 1) * cos - sq),
            (a + 1) + (a - 1) * cos + sq,
            -2 * ((a - 1) + (a + 1) * cos),
            (a + 1) + (a - 1) * cos - sq)
    }

    companion object {
        fun softClip(x: Float): Float {
            val ax = abs(x)
            if (ax > 3f) return if (x > 0) 0.98f else -0.98f
            val x2 = x * x
            return 0.98f * x * (27f + x2) / (27f + 9f * x2)
        }
    }
}

/**
 * Media3 audio processor: PCM16 in, stereo PCM16 out. Downmix (float,
 * no clamp) -> cinema DSP (when on) -> limiter/normaliser. Non-PCM16
 * passes through untouched (named ceiling, as Channel 3).
 */
class CinemaAudioProcessor : AudioProcessor {
    @Volatile var cinemaOn: Boolean = false
    @Volatile var preset: CinemaPreset = CinemaPreset.DRAMA
    @Volatile var night: Boolean = false
    @Volatile var intensity: Float = 0.55f
    @Volatile var voicing: OutputVoicing = OutputVoicing.SPEAKER

    private var inputFormat: AudioFormat = AudioFormat.NOT_SET
    private var outputFormat: AudioFormat = AudioFormat.NOT_SET
    private var output: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var dsp: CinemaDsp? = null
    private var limiter: CinemaLimiter? = null
    private var floatScratch = FloatArray(8192)
    private var ended = false

    override fun configure(input: AudioFormat): AudioFormat {
        inputFormat = input
        if (input.encoding != C.ENCODING_PCM_16BIT) {
            outputFormat = input; dsp = null
            return outputFormat
        }
        outputFormat = AudioFormat(input.sampleRate, 2, C.ENCODING_PCM_16BIT)
        dsp = CinemaDsp(input.sampleRate)
        if (limiter == null) limiter = CinemaLimiter(input.sampleRate)
        return outputFormat
    }

    override fun isActive(): Boolean = outputFormat != AudioFormat.NOT_SET

    override fun queueInput(input: ByteBuffer) {
        val frames = input.remaining() / inputFormat.bytesPerFrame
        if (frames == 0) return
        if (dsp == null) {
            val out = ByteBuffer.allocateDirect(input.remaining())
                .order(ByteOrder.nativeOrder())
            out.put(input); out.flip(); output = out
            return
        }
        if (floatScratch.size < frames * 2) floatScratch = FloatArray(frames * 2)
        input.order(ByteOrder.nativeOrder())
        val ch = inputFormat.channelCount
        val gains = Downmix.gains(ch)
        for (i in 0 until frames) {
            var l = 0f; var r = 0f
            for (c in 0 until ch) {
                val s = input.getShort() / 32768f
                l += s * gains[0][c]; r += s * gains[1][c]
            }
            floatScratch[i * 2] = l; floatScratch[i * 2 + 1] = r
        }
        val params = CinemaPresets.scaled(preset, intensity)
        // Night is effective on its own: toggling it must audibly tame
        // peaks even if Cinema Mode is off (0.4.1 sheet toggle could
        // appear dead for exactly this reason).
        dsp!!.process(floatScratch, frames, params, night, voicing,
            cinemaOn || night)
        // Loudness normalisation strength follows the preset when Cinema
        // is on; off/Bypass keeps gentle levelling + limiter safety.
        // Night: gentle levelling only, so dialogue bed is not pulled
        // down by loud programme peaks.
        val levelling = when {
            night -> 0.15f
            cinemaOn && voicing != OutputVoicing.BYPASS -> params.levelling
            else -> 0.7f
        }
        val ceiling = if (night) 0.17f else 0.891f
        limiter!!.process(floatScratch, frames, levelling, ceiling,
            night = night)
        val out = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames * 2) {
            out.putShort((floatScratch[i] * 32767f).toInt()
                .coerceIn(-32768, 32767).toShort())
        }
        out.flip(); output = out
    }

    override fun queueEndOfStream() { ended = true }
    override fun getOutput(): ByteBuffer {
        val out = output; output = AudioProcessor.EMPTY_BUFFER; return out
    }
    override fun isEnded(): Boolean = ended && output == AudioProcessor.EMPTY_BUFFER
    override fun flush() {
        output = AudioProcessor.EMPTY_BUFFER; ended = false
        if (dsp != null && inputFormat != AudioFormat.NOT_SET)
            dsp = CinemaDsp(inputFormat.sampleRate)
        // Limiter kept across flush/seek so levelling does not jump.
    }
    override fun reset() {
        flush()
        inputFormat = AudioFormat.NOT_SET
        outputFormat = AudioFormat.NOT_SET
        dsp = null; limiter = null
    }
}
