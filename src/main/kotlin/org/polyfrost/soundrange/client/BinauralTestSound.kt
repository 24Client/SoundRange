package org.polyfrost.soundrange.client

import org.apache.logging.log4j.LogManager
import org.lwjgl.openal.AL10
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Generates and plays dry broadband calibration pulses for Binaural Speakers setup:
 * - Pure single-channel Ear-Null isolation pulses (injected directly before RACE via [RaceOutputBridge])
 * - 360-degree orbiting HRTF + RACE pulses (played via OpenAL Soft relative to the listener's head)
 */
object BinauralTestSound {
    private val LOGGER = LogManager.getLogger("SoundRange/CalibrationAudio")

    const val SAMPLE_RATE = 44100
    const val LOOP_SAMPLES = (SAMPLE_RATE * 1.6).toInt()
    private const val AL_SOURCE_SPATIALIZE_SOFT = 0x1214
    private const val TEST_GAIN = 0.72f
    private const val ORBIT_RADIUS = 2.0f

    @Volatile
    private var boundExecutor: Executor? = null

    @Volatile
    private var playingOrbit = false

    @Volatile
    private var orbitAngleRad = -PI.toFloat() / 2.0f

    // Accessed exclusively on SoundFix's SoundEngineExecutor thread
    private var bufferId = 0
    private var sourceId = 0

    @JvmStatic
    fun bindExecutor(executor: Executor?) {
        boundExecutor = executor
    }

    @JvmStatic
    fun isOrbitPlaying(): Boolean = playingOrbit

    @JvmStatic
    fun isAnyTestPlaying(): Boolean = playingOrbit || RaceOutputBridge.getIsolationPulseChannel() != 0

    @JvmStatic
    fun onContextReset() {
        playingOrbit = false
        bufferId = 0
        sourceId = 0
    }

    @JvmStatic
    fun startIsolation(rightSide: Boolean) {
        stopOrbit()
        RaceOutputBridge.setIsolationPulseChannel(if (rightSide) 2 else 1)
    }

    @JvmStatic
    fun startOrbit(initialAngleRad: Float = orbitAngleRad) {
        RaceOutputBridge.setIsolationPulseChannel(0)
        orbitAngleRad = initialAngleRad
        val exec = boundExecutor ?: return
        playingOrbit = true
        exec.execute { startOrbitOnAlThread(initialAngleRad) }
    }

    @JvmStatic
    fun updateOrbitAngle(angleRad: Float) {
        orbitAngleRad = angleRad
        if (!playingOrbit) return
        val exec = boundExecutor ?: return
        exec.execute { updatePositionOnAlThread(angleRad) }
    }

    @JvmStatic
    fun stopAll() {
        RaceOutputBridge.setIsolationPulseChannel(0)
        stopOrbit()
    }

    private fun stopOrbit() {
        val wasPlaying = playingOrbit
        playingOrbit = false
        val exec = boundExecutor ?: return
        if (!wasPlaying && sourceId == 0) return
        exec.execute { stopOnAlThread() }
    }

    /**
     * Synthesizes a dry, broadband pulsed signal as normalized floats in `[-0.85, 0.85]`
     * at the requested sample rate (4 pulses per 1.6 s loop).
     */
    fun synthesizeCalibrationPulseFloat(sampleRate: Int = SAMPLE_RATE): FloatArray {
        val sr = sampleRate.coerceIn(8000, 192000)
        val totalSamples = (sr * 1.6).toInt()
        val out = FloatArray(totalSamples)
        val pulsePeriod = (sr * 0.40).toInt().coerceAtLeast(1)
        val pulseLength = (sr * 0.145).toInt()
        val attackSamples = (sr * 0.0015).toInt().coerceAtLeast(1)
        val tailSamples = (sr * 0.005).toInt().coerceAtLeast(1)

        var rng = 0x5A17C0DE
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        var b3 = 0.0
        var b4 = 0.0
        var b5 = 0.0
        var b6 = 0.0
        var hpX1 = 0.0
        var hpY1 = 0.0
        val hpAlpha = exp(-2.0 * PI * 220.0 / sr)

        for (i in 0 until totalSamples) {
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

            val tSec = posInCycle.toDouble() / sr
            val clickEnv = exp(-tSec / 0.0022)
            val click = (white * 0.45 + sin(2.0 * PI * 2400.0 * tSec) * 0.20) * clickEnv

            val attack = if (posInCycle < attackSamples) posInCycle.toDouble() / attackSamples else 1.0
            val decay = exp(-tSec / 0.048)
            val tailFade = if (posInCycle > pulseLength - tailSamples) {
                (pulseLength - posInCycle).toDouble() / tailSamples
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
        for (i in out.indices) {
            out[i] *= norm
        }
        return out
    }

    fun synthesizeCalibrationPulsePcm16(): ShortArray {
        val floats = synthesizeCalibrationPulseFloat(SAMPLE_RATE)
        return ShortArray(floats.size) { idx ->
            (floats[idx] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun startOrbitOnAlThread(initialAngleRad: Float) {
        try {
            if (!playingOrbit) return
            AL10.alGetError()

            if (bufferId == 0) {
                val pcm = synthesizeCalibrationPulsePcm16()
                val buf = ByteBuffer.allocateDirect(pcm.size * 2).order(ByteOrder.nativeOrder())
                for (s in pcm) buf.putShort(s)
                buf.flip()

                val genBuf = AL10.alGenBuffers()
                if (genBuf == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                    playingOrbit = false
                    return
                }
                AL10.alBufferData(genBuf, AL10.AL_FORMAT_MONO16, buf, SAMPLE_RATE)
                if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                    AL10.alDeleteBuffers(genBuf)
                    playingOrbit = false
                    return
                }
                bufferId = genBuf
            }

            if (sourceId == 0) {
                val genSrc = AL10.alGenSources()
                if (genSrc == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                    playingOrbit = false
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
            updatePositionOnAlThread(initialAngleRad)

            if (AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
                AL10.alSourcePlay(sourceId)
            }
        } catch (t: Throwable) {
            playingOrbit = false
            LOGGER.warn("Failed to start orbiting calibration test sound", t)
        }
    }

    private fun updatePositionOnAlThread(angleRad: Float) {
        val src = sourceId
        if (src == 0) return
        // OpenAL listener faces -Z, with +X to the right and -X to the left:
        // angle = 0 -> Front (0, 0, -R), +pi/2 -> Right (+R, 0, 0), pi -> Behind (0, 0, +R), -pi/2 -> Left (-R, 0, 0)
        val x = (sin(angleRad.toDouble()) * ORBIT_RADIUS).toFloat()
        val z = (-cos(angleRad.toDouble()) * ORBIT_RADIUS).toFloat()
        AL10.alSource3f(src, AL10.AL_POSITION, x, 0.0f, z)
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
