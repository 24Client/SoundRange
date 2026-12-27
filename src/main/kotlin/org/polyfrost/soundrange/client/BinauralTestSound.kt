package org.polyfrost.soundrange.client

import org.apache.logging.log4j.LogManager
import org.lwjgl.openal.AL10
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * Generates and plays a dry, broadband pulsed calibration sound hard-panned Left or Right
 * directly through SoundFix's active HRTF OpenAL context (and therefore through the RACE bridge).
 */
object BinauralTestSound {
    private val LOGGER = LogManager.getLogger("SoundRange/CalibrationAudio")

    const val SAMPLE_RATE = 44100
    const val LOOP_SAMPLES = (SAMPLE_RATE * 1.6).toInt() // 4 pulses at 0.40s intervals
    private const val AL_SOURCE_SPATIALIZE_SOFT = 0x1214
    private const val TEST_GAIN = 0.72f
    private const val LATERAL_DISTANCE = 2.0f

    @Volatile
    private var boundExecutor: Executor? = null

    @Volatile
    private var playing = false

    @Volatile
    private var rightSide = false

    // Accessed exclusively on SoundFix's SoundEngineExecutor thread
    private var bufferId = 0
    private var sourceId = 0

    @JvmStatic
    fun bindExecutor(executor: Executor?) {
        boundExecutor = executor
    }

    @JvmStatic
    fun isPlaying(): Boolean = playing

    @JvmStatic
    fun isRightSide(): Boolean = rightSide

    @JvmStatic
    fun onContextReset() {
        playing = false
        bufferId = 0
        sourceId = 0
    }

    @JvmStatic
    fun start(playRight: Boolean = rightSide) {
        rightSide = playRight
        val exec = boundExecutor ?: return
        playing = true
        exec.execute { startOnAlThread(playRight) }
    }

    @JvmStatic
    fun stop() {
        val wasPlaying = playing
        playing = false
        val exec = boundExecutor ?: return
        if (!wasPlaying && sourceId == 0) return
        exec.execute { stopOnAlThread() }
    }

    @JvmStatic
    fun setSide(playRight: Boolean) {
        rightSide = playRight
        if (!playing) return
        val exec = boundExecutor ?: return
        exec.execute { updatePositionOnAlThread(playRight) }
    }

    /**
     * Synthesizes a completely dry, broadband 44.1 kHz mono PCM loop consisting of 4 crisp
     * filtered pink-noise + transient click pulses (no pure sine tones, no reverb).
     */
    fun synthesizeCalibrationPulsePcm16(): ShortArray {
        val out = FloatArray(LOOP_SAMPLES)
        val pulsePeriod = (SAMPLE_RATE * 0.40).toInt()
        val pulseLength = (SAMPLE_RATE * 0.145).toInt()
        val attackSamples = (SAMPLE_RATE * 0.0015).toInt().coerceAtLeast(1)

        // Deterministic xorshift32 PRNG for reproducible pink-noise bursts
        var rng = 0x5A17C0DE
        // Paul Kellet pink-noise filter state
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        var b3 = 0.0
        var b4 = 0.0
        var b5 = 0.0
        var b6 = 0.0
        // Gentle 220 Hz HPF to keep low rumble out of the localization test burst
        var hpX1 = 0.0
        var hpY1 = 0.0
        val hpAlpha = exp(-2.0 * PI * 220.0 / SAMPLE_RATE)

        for (i in 0 until LOOP_SAMPLES) {
            val posInCycle = i % pulsePeriod
            if (posInCycle >= pulseLength) {
                out[i] = 0.0f
                continue
            }

            rng = rng xor (rng shl 13)
            rng = rng xor (rng ushr 17)
            rng = rng xor (rng shl 5)
            val white = ((rng and 0x7FFFFFFF).toDouble() / 0x3FFFFFFF.toDouble()) - 1.0

            b0 = 0.99886 * b0 + white * 0.0555179
            b1 = 0.99332 * b1 + white * 0.0750759
            b2 = 0.96900 * b2 + white * 0.1538520
            b3 = 0.86650 * b3 + white * 0.3104856
            b4 = 0.55000 * b4 + white * 0.5329522
            b5 = -0.7616 * b5 - white * 0.0168980
            val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362) * 0.12
            b6 = white * 0.115926

            // Crisp wooden-tick onset during the first 6 ms gives sharp ITD localization cue
            val tSec = posInCycle.toDouble() / SAMPLE_RATE
            val clickEnv = exp(-tSec / 0.0022)
            val click = (white * 0.45 + sin(2.0 * PI * 2400.0 * tSec) * 0.20) * clickEnv

            // Smooth burst envelope: 1.5 ms attack + exponential decay with clean fade-out tail
            val attack = if (posInCycle < attackSamples) posInCycle.toDouble() / attackSamples else 1.0
            val decay = exp(-tSec / 0.048)
            val tailFade = if (posInCycle > pulseLength - 220) {
                (pulseLength - posInCycle).toDouble() / 220.0
            } else {
                1.0
            }

            val raw = (pink * decay + click) * attack * tailFade
            val hp = hpAlpha * (hpY1 + raw - hpX1)
            hpX1 = raw
            hpY1 = hp
            out[i] = hp.toFloat()
        }

        var peak = 0.0001f
        for (v in out) {
            val a = abs(v)
            if (a > peak) peak = a
        }
        val norm = 0.85f / peak
        return ShortArray(LOOP_SAMPLES) { idx ->
            (out[idx] * norm * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun startOnAlThread(playRight: Boolean) {
        try {
            if (!playing) return
            AL10.alGetError()

            if (bufferId == 0) {
                val pcm = synthesizeCalibrationPulsePcm16()
                val buf = ByteBuffer.allocateDirect(pcm.size * 2).order(ByteOrder.nativeOrder())
                for (s in pcm) buf.putShort(s)
                buf.flip()

                val genBuf = AL10.alGenBuffers()
                if (genBuf == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                    playing = false
                    return
                }
                AL10.alBufferData(genBuf, AL10.AL_FORMAT_MONO16, buf, SAMPLE_RATE)
                if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                    AL10.alDeleteBuffers(genBuf)
                    playing = false
                    return
                }
                bufferId = genBuf
            }

            if (sourceId == 0) {
                val genSrc = AL10.alGenSources()
                if (genSrc == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                    playing = false
                    return
                }
                sourceId = genSrc
            }

            AL10.alSourcei(sourceId, AL10.AL_BUFFER, bufferId)
            AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE)
            AL10.alSourcei(sourceId, AL10.AL_LOOPING, AL10.AL_TRUE)
            AL10.alSourcei(sourceId, AL_SOURCE_SPATIALIZE_SOFT, AL10.AL_TRUE)
            AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0f)
            AL10.alSourcef(sourceId, AL10.AL_GAIN, TEST_GAIN)
            AL10.alSourcef(sourceId, AL10.AL_PITCH, 1.0f)
            updatePositionOnAlThread(playRight)

            if (AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
                AL10.alSourcePlay(sourceId)
            }
        } catch (t: Throwable) {
            playing = false
            LOGGER.warn("Failed to start binaural speaker calibration test sound", t)
        }
    }

    private fun updatePositionOnAlThread(playRight: Boolean) {
        val src = sourceId
        if (src == 0) return
        val x = if (playRight) LATERAL_DISTANCE else -LATERAL_DISTANCE
        AL10.alSource3f(src, AL10.AL_POSITION, x, 0.0f, 0.0f)
    }

    private fun stopOnAlThread() {
        try {
            val src = sourceId
            if (src != 0) {
                AL10.alSourceStop(src)
                AL10.alSourcei(src, AL10.AL_BUFFER, 0)
                AL10.alDeleteSources(src)
                sourceId = 0
            }
        } catch (t: Throwable) {
            LOGGER.debug("Failed to stop calibration test sound cleanly", t)
            sourceId = 0
        }
    }
}
