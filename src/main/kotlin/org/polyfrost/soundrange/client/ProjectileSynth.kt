package org.polyfrost.soundrange.client

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

enum class ProjectileKind(
    val nominalSpeedBps: Double,
    val minActiveSpeedBps: Double,
    val baseGain: Float,
) {
    ARROW(nominalSpeedBps = 52.0, minActiveSpeedBps = 4.0, baseGain = 0.58f),
    FIREBALL(nominalSpeedBps = 24.0, minActiveSpeedBps = 2.0, baseGain = 0.68f),
    ENDER_PEARL(nominalSpeedBps = 28.0, minActiveSpeedBps = 3.0, baseGain = 0.52f),
    FALLING_TNT(nominalSpeedBps = 22.0, minActiveSpeedBps = 4.5, baseGain = 0.62f),
    THROWN_LIGHT(nominalSpeedBps = 26.0, minActiveSpeedBps = 4.0, baseGain = 0.34f),
}

/**
 * Pure procedural 44.1 kHz 16-bit mono PCM synthesizer for seamless looping projectile flight sounds.
 * Uses only original acoustic DSP math (pink noise, state-variable band-pass filters, turbulence modulation,
 * and equal-power circular crossfading) — zero external audio assets required.
 */
object ProjectileSynth {
    const val SAMPLE_RATE = 44100
    private const val LOOP_SECONDS = 2.0
    private const val XFADE_SECONDS = 0.25
    const val LOOP_SAMPLES = (SAMPLE_RATE * LOOP_SECONDS).toInt()
    private const val XFADE_SAMPLES = (SAMPLE_RATE * XFADE_SECONDS).toInt()
    private const val WARMUP_SAMPLES = 4410

    fun synthesizePcm16(kind: ProjectileKind): ShortArray {
        val total = WARMUP_SAMPLES + LOOP_SAMPLES + XFADE_SAMPLES
        val raw = when (kind) {
            ProjectileKind.ARROW -> generateArrow(total)
            ProjectileKind.FIREBALL -> generateFireball(total)
            ProjectileKind.ENDER_PEARL -> generateEnderPearl(total)
            ProjectileKind.FALLING_TNT -> generateFallingTnt(total)
            ProjectileKind.THROWN_LIGHT -> generateThrownLight(total)
        }

        // Extract seamless circular loop with equal-power cosine crossfade between tail and head
        val loop = DoubleArray(LOOP_SAMPLES)
        for (i in 0 until LOOP_SAMPLES) {
            loop[i] = raw[WARMUP_SAMPLES + i]
        }
        for (i in 0 until XFADE_SAMPLES) {
            val u = i.toDouble() / XFADE_SAMPLES
            val fadeIn = sin(u * PI * 0.5)
            val fadeOut = cos(u * PI * 0.5)
            val tailSample = raw[WARMUP_SAMPLES + LOOP_SAMPLES + i]
            loop[i] = loop[i] * fadeIn + tailSample * fadeOut
        }

        // Normalize gently with soft saturation so every loop has clean headroom without clipping
        var peak = 1e-6
        for (s in loop) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        val scale = 0.82 / peak
        val pcm = ShortArray(LOOP_SAMPLES)
        for (i in 0 until LOOP_SAMPLES) {
            val shaped = tanh(loop[i] * scale * 1.15)
            pcm[i] = (shaped * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        return pcm
    }

    fun toDirectByteBuffer(pcm: ShortArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in pcm) {
            buf.putShort(sample)
        }
        buf.flip()
        return buf
    }

    private fun generateArrow(count: Int): DoubleArray {
        val rng = Random(101L)
        val pink = PinkNoise(rng)
        val bodyFilter = SvBandPass(1350.0, 1.6)
        val edgeFilter = SvBandPass(2550.0, 4.4)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            // Subtle fletching-spin aerodynamic flutter (~16-23 Hz)
            val flutter = 1.0 + 0.14 * sin(2.0 * PI * 16.0 * t) + 0.08 * sin(2.0 * PI * 23.0 * t)
            val body = bodyFilter.process(n) * 1.15
            val slice = edgeFilter.process(n) * 0.72
            out[i] = (body + slice) * flutter
        }
        return out
    }

    private fun generateFireball(count: Int): DoubleArray {
        val rng = Random(202L)
        val pink = PinkNoise(rng)
        val lowRoar = SvBandPass(185.0, 1.05)
        val midJet = SvBandPass(680.0, 1.35)
        val crackleFilter = SvBandPass(2600.0, 2.6)
        val out = DoubleArray(count)

        var crackleEnv = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()

            // Organic flame turbulence modulation (periodic over 2.0s loop)
            val flicker = 0.80 +
                0.15 * sin(2.0 * PI * 3.5 * t) +
                0.10 * sin(2.0 * PI * 6.0 * t + 0.8) +
                0.07 * sin(2.0 * PI * 9.5 * t + 2.1)

            // Sparse ember crackle pops (~18 pops/sec)
            if (rng.nextDouble() < 18.0 / SAMPLE_RATE) {
                crackleEnv = 0.65 + rng.nextDouble() * 0.55
            }
            val crackleImpulse = (rng.nextDouble() * 2.0 - 1.0) * crackleEnv
            crackleEnv *= 0.992

            val roar = lowRoar.process(n) * 1.65 * flicker
            val jet = midJet.process(n) * 0.85 * (1.15 - 0.25 * flicker)
            val crackle = crackleFilter.process(crackleImpulse) * 0.75
            out[i] = roar + jet + crackle
        }
        return out
    }

    private fun generateEnderPearl(count: Int): DoubleArray {
        val rng = Random(303L)
        val pink = PinkNoise(rng)
        val whooshFilter = SvBandPass(1050.0, 1.55)
        val shimmerFilter = SvBandPass(1900.0, 4.8)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val whoosh = whooshFilter.process(n) * 1.15
            val shimmerNoise = shimmerFilter.process(n) * 0.42 * (0.75 + 0.25 * sin(2.0 * PI * 5.0 * t))

            // Subtle ethereal Ender/Portal harmonic hum (phase-locked to 2.0s loop)
            val mod = 0.7 + 0.3 * sin(2.0 * PI * 2.5 * t)
            val hum = (
                0.50 * sin(2.0 * PI * 260.0 * t) +
                    0.35 * sin(2.0 * PI * 390.0 * t + 0.6) +
                    0.22 * sin(2.0 * PI * 522.0 * t + 1.4) +
                    0.12 * sin(2.0 * PI * 780.0 * t + 2.2)
                ) * 0.14 * mod

            out[i] = whoosh + shimmerNoise + hum
        }
        return out
    }

    private fun generateFallingTnt(count: Int): DoubleArray {
        val rng = Random(404L)
        val pink = PinkNoise(rng)
        val windFilter = SvBandPass(520.0, 1.3)
        val whistleFilter = SvBandPass(920.0, 8.5)
        val sizzleFilter = SvBandPass(3500.0, 1.8)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val wind = windFilter.process(n) * 1.10
            // Soft aerodynamic falling whistle + subtle resonant tone
            val whistle = whistleFilter.process(n) * 0.65 + sin(2.0 * PI * 920.0 * t) * 0.045
            // Subtle gunpowder fuse hiss undertone
            val sputter = 0.72 + 0.28 * sin(2.0 * PI * 14.0 * t) * sin(2.0 * PI * 21.0 * t)
            val sizzle = sizzleFilter.process(rng.nextDouble() * 2.0 - 1.0) * 0.22 * sputter
            out[i] = wind + whistle + sizzle
        }
        return out
    }

    private fun generateThrownLight(count: Int): DoubleArray {
        val rng = Random(505L)
        val pink = PinkNoise(rng)
        val whooshFilter = SvBandPass(840.0, 1.6)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val mod = 0.90 + 0.10 * sin(2.0 * PI * 11.0 * t)
            out[i] = whooshFilter.process(n) * 1.2 * mod
        }
        return out
    }

    /**
     * Paul Kellet's accurate 1/f pink noise filter.
     */
    private class PinkNoise(private val rng: Random) {
        private var b0 = 0.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var b3 = 0.0
        private var b4 = 0.0
        private var b5 = 0.0
        private var b6 = 0.0

        fun next(): Double {
            val white = rng.nextDouble() * 2.0 - 1.0
            b0 = 0.99886 * b0 + white * 0.0555179
            b1 = 0.99332 * b1 + white * 0.0750759
            b2 = 0.96900 * b2 + white * 0.1538520
            b3 = 0.86650 * b3 + white * 0.3104856
            b4 = 0.55000 * b4 + white * 0.5329522
            b5 = -0.7616 * b5 - white * 0.0168980
            val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362
            b6 = white * 0.115926
            return pink * 0.11
        }
    }

    /**
     * 2-pole Chamberlin State-Variable Band-Pass Filter.
     */
    private class SvBandPass(centerHz: Double, q: Double) {
        private val f = 2.0 * sin(PI * centerHz / SAMPLE_RATE)
        private val damp = 1.0 / q
        private var low = 0.0
        private var band = 0.0

        fun process(input: Double): Double {
            low += f * band
            val high = input - low - damp * band
            band += f * high
            return band
        }
    }
}
