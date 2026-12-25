package org.polyfrost.soundrange.client

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

enum class ProjectileKind(
    val nominalSpeedBps: Double,
    val minActiveSpeedBps: Double,
    val baseGain: Float,
) {
    ARROW(nominalSpeedBps = 50.0, minActiveSpeedBps = 4.0, baseGain = 0.34f),
    FIREBALL(nominalSpeedBps = 24.0, minActiveSpeedBps = 2.0, baseGain = 0.40f),
    ENDER_PEARL(nominalSpeedBps = 28.0, minActiveSpeedBps = 3.0, baseGain = 0.30f),
    FALLING_TNT(nominalSpeedBps = 22.0, minActiveSpeedBps = 4.5, baseGain = 0.31f),
    THROWN_LIGHT(nominalSpeedBps = 26.0, minActiveSpeedBps = 4.0, baseGain = 0.17f),
}

/**
 * Pure procedural 44.1 kHz 16-bit mono PCM synthesizer for seamless looping projectile flight sounds.
 * Uses a shared aerodynamic air-whoosh base layer across arrows, fireballs, and ender pearls,
 * then RMS-matches and mixes strong character layers (vanilla portal.ogg for pearls, vanilla fire.ogg
 * + combustion roar for fireballs) so each projectile is immediately identifiable and balanced in loudness.
 */
object ProjectileSynth {
    const val SAMPLE_RATE = 44100
    private const val LOOP_SECONDS = 2.0
    private const val XFADE_SECONDS = 0.25
    const val LOOP_SAMPLES = (SAMPLE_RATE * LOOP_SECONDS).toInt()
    private const val XFADE_SAMPLES = (SAMPLE_RATE * XFADE_SECONDS).toInt()
    private const val WARMUP_SAMPLES = 4410
    private const val TARGET_FINAL_RMS = 0.26

    fun synthesizePcm16(kind: ProjectileKind, vanillaOverlayMono44k: DoubleArray? = null): ShortArray {
        val total = WARMUP_SAMPLES + LOOP_SAMPLES + XFADE_SAMPLES
        val loop = when (kind) {
            ProjectileKind.ARROW -> extractSeamlessLoop(generateSharedAirWhoosh(total, seed = 101L, flutterStrength = 1.0))
            ProjectileKind.FIREBALL -> buildFireballLoop(total, vanillaOverlayMono44k)
            ProjectileKind.ENDER_PEARL -> buildEnderPearlLoop(total, vanillaOverlayMono44k)
            ProjectileKind.FALLING_TNT -> extractSeamlessLoop(generateFallingTnt(total))
            ProjectileKind.THROWN_LIGHT -> extractSeamlessLoop(generateThrownLight(total))
        }

        // Normalize every finished projectile to consistent perceptual RMS loudness so no projectile
        // sounds overly quiet or overly piercing compared to the others.
        normalizeRmsInPlace(loop, TARGET_FINAL_RMS)

        val pcm = ShortArray(LOOP_SAMPLES)
        for (i in 0 until LOOP_SAMPLES) {
            val shaped = tanh(loop[i] * 1.05)
            pcm[i] = (shaped * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        return pcm
    }

    /**
     * Converts decoded PCM16 audio of any sample rate and channel count into a seamless 2.0-second
     * 44.1 kHz mono DoubleArray loop, automatically picking the loudest active window of the clip.
     */
    fun prepareSeamlessOverlay(
        pcmBytes: ByteBuffer,
        sourceSampleRate: Float,
        channels: Int,
        bigEndian: Boolean = false,
    ): DoubleArray? {
        if (channels <= 0 || sourceSampleRate <= 0f) return null
        val dup = pcmBytes.duplicate().order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val frameBytes = channels * 2
        val totalFrames = dup.remaining() / frameBytes
        if (totalFrames < 1024) return null

        val srcMono = DoubleArray(totalFrames)
        for (f in 0 until totalFrames) {
            var sum = 0.0
            for (c in 0 until channels) {
                sum += dup.short.toDouble() / 32768.0
            }
            srcMono[f] = sum / channels
        }

        val ratio = sourceSampleRate.toDouble() / SAMPLE_RATE.toDouble()
        val resampledLen = (totalFrames / ratio).toInt().coerceAtLeast(1)
        val resampled = DoubleArray(resampledLen)
        for (i in 0 until resampledLen) {
            val srcPos = i * ratio
            val idx0 = floor(srcPos).toInt().coerceIn(0, totalFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(totalFrames - 1)
            val frac = srcPos - idx0
            resampled[i] = srcMono[idx0] * (1.0 - frac) + srcMono[idx1] * frac
        }

        // Pick the loudest 2.0-second window so quiet fade-ins in vanilla clips (like portal.ogg) are skipped
        val windowLen = LOOP_SAMPLES + XFADE_SAMPLES
        val bestStart = findLoudestWindowStart(resampled, windowLen)

        val out = DoubleArray(LOOP_SAMPLES)
        for (i in 0 until LOOP_SAMPLES) {
            out[i] = resampled[(bestStart + i) % resampledLen]
        }
        for (i in 0 until XFADE_SAMPLES) {
            val u = i.toDouble() / XFADE_SAMPLES
            val fadeIn = sin(u * PI * 0.5)
            val fadeOut = cos(u * PI * 0.5)
            val tail = resampled[(bestStart + LOOP_SAMPLES + i) % resampledLen]
            out[i] = out[i] * fadeIn + tail * fadeOut
        }
        return out
    }

    fun toDirectByteBuffer(pcm: ShortArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in pcm) {
            buf.putShort(sample)
        }
        buf.flip()
        return buf
    }

    private fun buildFireballLoop(total: Int, vanillaFireOverlay: DoubleArray?): DoubleArray {
        // Shared noticeable whipping-air base + deep jet-flame rumble + CRANKED vanilla fire.ogg crackle/roar
        val airBase = extractSeamlessLoop(generateSharedAirWhoosh(total, seed = 201L, flutterStrength = 0.65))
        val flameRoar = extractSeamlessLoop(generateFireballRoar(total))
        normalizeRmsInPlace(airBase, 0.22)
        normalizeRmsInPlace(flameRoar, 0.22)

        val out = DoubleArray(LOOP_SAMPLES)
        if (vanillaFireOverlay != null && vanillaFireOverlay.size == LOOP_SAMPLES) {
            val fireLayer = vanillaFireOverlay.copyOf()
            // Gently compress sharp crackle spikes before RMS matching so the continuous fire roar is loud & rich
            softCompressInPlace(fireLayer, drive = 2.4)
            normalizeRmsInPlace(fireLayer, 0.22)

            for (i in 0 until LOOP_SAMPLES) {
                out[i] = airBase[i] * 0.68 + flameRoar[i] * 0.55 + fireLayer[i] * 1.15
            }
        } else {
            for (i in 0 until LOOP_SAMPLES) {
                out[i] = airBase[i] * 0.75 + flameRoar[i] * 1.10
            }
        }
        return out
    }

    private fun buildEnderPearlLoop(total: Int, vanillaPortalOverlay: DoubleArray?): DoubleArray {
        // Lighter air-whoosh base so the CRANKED swirling vanilla portal.ogg is unmistakably dominant
        val airBase = extractSeamlessLoop(generateSharedAirWhoosh(total, seed = 301L, flutterStrength = 0.45))
        val enderChorus = extractSeamlessLoop(generateEnderChorus(total))
        normalizeRmsInPlace(airBase, 0.22)
        normalizeRmsInPlace(enderChorus, 0.22)

        val out = DoubleArray(LOOP_SAMPLES)
        if (vanillaPortalOverlay != null && vanillaPortalOverlay.size == LOOP_SAMPLES) {
            val portalLayer = vanillaPortalOverlay.copyOf()
            softCompressInPlace(portalLayer, drive = 2.2)
            normalizeRmsInPlace(portalLayer, 0.22)

            for (i in 0 until LOOP_SAMPLES) {
                out[i] = airBase[i] * 0.36 + enderChorus[i] * 0.22 + portalLayer[i] * 1.25
            }
        } else {
            for (i in 0 until LOOP_SAMPLES) {
                out[i] = airBase[i] * 0.42 + enderChorus[i] * 1.15
            }
        }
        return out
    }

    private fun extractSeamlessLoop(raw: DoubleArray): DoubleArray {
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
        return loop
    }

    private fun findLoudestWindowStart(samples: DoubleArray, windowLen: Int): Int {
        if (samples.size <= windowLen) return 0
        val step = 2205 // 50ms search step
        var bestStart = 0
        var bestEnergy = -1.0
        var start = 0
        while (start + windowLen <= samples.size) {
            var energy = 0.0
            var i = start
            val end = start + windowLen
            while (i < end) {
                val s = samples[i]
                energy += s * s
                i += 4
            }
            if (energy > bestEnergy) {
                bestEnergy = energy
                bestStart = start
            }
            start += step
        }
        return bestStart
    }

    private fun softCompressInPlace(samples: DoubleArray, drive: Double) {
        var rmsSq = 0.0
        for (s in samples) rmsSq += s * s
        val rms = sqrt(rmsSq / samples.size.coerceAtLeast(1)).coerceAtLeast(1e-6)
        val scale = drive / (rms * 3.0)
        for (i in samples.indices) {
            samples[i] = tanh(samples[i] * scale)
        }
    }

    private fun normalizeRmsInPlace(samples: DoubleArray, targetRms: Double) {
        var sumSq = 0.0
        for (s in samples) sumSq += s * s
        val rms = sqrt(sumSq / samples.size.coerceAtLeast(1))
        if (rms < 1e-6) return
        val scale = targetRms / rms
        var peak = 1e-6
        for (i in samples.indices) {
            val v = samples[i] * scale
            samples[i] = v
            val a = abs(v)
            if (a > peak) peak = a
        }
        // Prevent extreme overshoot while preserving RMS target
        if (peak > 1.35) {
            val peakLimit = 1.35 / peak
            for (i in samples.indices) {
                samples[i] *= peakLimit
            }
        }
    }

    /**
     * Shared aerodynamic whipping-air base layer used across arrows, fireballs, and ender pearls.
     */
    private fun generateSharedAirWhoosh(count: Int, seed: Long, flutterStrength: Double): DoubleArray {
        val rng = Random(seed)
        val pink = PinkNoise(rng)
        val lowBodyFilter = SvBandPass(780.0, 1.4)
        val midBodyFilter = SvBandPass(1480.0, 1.7)
        val edgeFilter = SvBandPass(2550.0, 4.2)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val flutter = 1.0 + flutterStrength * (0.14 * sin(2.0 * PI * 16.0 * t) + 0.08 * sin(2.0 * PI * 23.0 * t))
            val low = lowBodyFilter.process(n) * 0.90
            val mid = midBodyFilter.process(n) * 1.15
            val slice = edgeFilter.process(n) * 0.78
            out[i] = (low + mid + slice) * flutter
        }
        return out
    }

    private fun generateFireballRoar(count: Int): DoubleArray {
        val rng = Random(202L)
        val pink = PinkNoise(rng)
        val lowRoar = SvBandPass(200.0, 1.05)
        val midJet = SvBandPass(620.0, 1.35)
        val crackleFilter = SvBandPass(2500.0, 2.5)
        val out = DoubleArray(count)

        var crackleEnv = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val flicker = 0.80 +
                0.15 * sin(2.0 * PI * 3.5 * t) +
                0.10 * sin(2.0 * PI * 6.0 * t + 0.8) +
                0.07 * sin(2.0 * PI * 9.5 * t + 2.1)

            if (rng.nextDouble() < 22.0 / SAMPLE_RATE) {
                crackleEnv = 0.65 + rng.nextDouble() * 0.55
            }
            val crackleImpulse = (rng.nextDouble() * 2.0 - 1.0) * crackleEnv
            crackleEnv *= 0.992

            val roar = lowRoar.process(n) * 1.85 * flicker
            val jet = midJet.process(n) * 0.95 * (1.15 - 0.25 * flicker)
            val crackle = crackleFilter.process(crackleImpulse) * 0.85
            out[i] = roar + jet + crackle
        }
        return out
    }

    private fun generateEnderChorus(count: Int): DoubleArray {
        val rng = Random(303L)
        val pink = PinkNoise(rng)
        val shimmerFilter = SvBandPass(1850.0, 5.2)
        val out = DoubleArray(count)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val n = pink.next()
            val warp = 0.65 + 0.35 * sin(2.0 * PI * 2.5 * t)
            val lfo = sin(2.0 * PI * 2.0 * t)
            val chorus = (
                0.48 * sin(2.0 * PI * 220.0 * t + 0.55 * lfo) +
                    0.36 * sin(2.0 * PI * 311.0 * t - 0.40 * lfo + 0.8) +
                    0.30 * sin(2.0 * PI * 440.0 * t + 0.30 * lfo + 1.5) +
                    0.22 * sin(2.0 * PI * 660.0 * t + 2.2)
                ) * warp
            val shimmer = shimmerFilter.process(n) * 0.45 * (0.70 + 0.30 * sin(2.0 * PI * 5.0 * t))
            out[i] = chorus + shimmer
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
            val whistle = whistleFilter.process(n) * 0.65 + sin(2.0 * PI * 920.0 * t) * 0.045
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
