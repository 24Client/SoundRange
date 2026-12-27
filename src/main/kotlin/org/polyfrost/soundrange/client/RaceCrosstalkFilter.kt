package org.polyfrost.soundrange.client

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Allocation-free RACE (Recursive Ambiophonic Crosstalk Elimination) stereo post-processing filter.
 *
 * Implements:
 *   L_out[n] = L_in[n] - g * BandLimit(R_out[n - d])
 *   R_out[n] = R_in[n] - g * BandLimit(L_out[n - d])
 *
 * Uses 4-point cubic Hermite fractional delay interpolation with smooth parameter slewing,
 * first-order Tustin band-limiting on the cancellation path (~165 Hz HPF, ~4800 Hz LPF)
 * for unconditional phase stability and natural head-shadowing, and a transparent C1 soft limiter.
 */
class RaceCrosstalkFilter(
    sampleRate: Int = 48000,
) {
    companion object {
        const val MIN_DELAY_MICROS = 50.0
        const val MAX_DELAY_MICROS = 250.0
        const val DEFAULT_DELAY_MICROS = 100.0

        const val MIN_STRENGTH = 0.30
        const val MAX_STRENGTH = 0.85
        const val DEFAULT_STRENGTH = 0.65

        private const val CANCEL_HPF_HZ = 165.0
        private const val CANCEL_LPF_HZ = 4800.0
        private const val PARAM_SMOOTH_SECONDS = 0.012
        private const val LIMITER_KNEE = 0.80
        private const val LIMITER_HEADROOM = 0.19
        private const val RING_SIZE = 128
        private const val RING_MASK = RING_SIZE - 1
        private const val DENORMAL_EPS = 1e-18
        private const val FEEDBACK_SAFETY_CLAMP = 4.0
    }

    private var sampleRateHz: Double = sampleRate.coerceIn(8000, 192000).toDouble()

    // Ring buffers storing past recursive outputs L_out and R_out
    private val ringL = DoubleArray(RING_SIZE)
    private val ringR = DoubleArray(RING_SIZE)
    private var writeIndex = 0

    // 1st-order Tustin LPF & HPF coefficients for the cancellation path
    private var lpB0 = 0.0
    private var lpA1 = 0.0
    private var hpB0 = 0.0
    private var hpA1 = 0.0

    // Filter state (R->L cancel path and L->R cancel path)
    private var rLpX1 = 0.0
    private var rLpY1 = 0.0
    private var rHpX1 = 0.0
    private var rHpY1 = 0.0

    private var lLpX1 = 0.0
    private var lLpY1 = 0.0
    private var lHpX1 = 0.0
    private var lHpY1 = 0.0

    // Parameter smoothing state
    private var smoothCoeff = 0.01
    private var targetDelaySamples = 0.0
    private var currentDelaySamples = 0.0
    private var targetGain = DEFAULT_STRENGTH
    private var currentGain = DEFAULT_STRENGTH

    init {
        configureSampleRate(sampleRate)
        setParameters(DEFAULT_DELAY_MICROS, DEFAULT_STRENGTH, immediate = true)
    }

    fun configureSampleRate(sampleRate: Int) {
        sampleRateHz = sampleRate.coerceIn(8000, 192000).toDouble()

        val lpfHz = CANCEL_LPF_HZ.coerceAtMost(sampleRateHz * 0.42)
        val kLp = tan(PI * lpfHz / sampleRateHz)
        val lpDen = 1.0 + kLp
        lpB0 = kLp / lpDen
        lpA1 = (kLp - 1.0) / lpDen

        val hpfHz = CANCEL_HPF_HZ.coerceAtMost(lpfHz * 0.25)
        val kHp = tan(PI * hpfHz / sampleRateHz)
        val hpDen = 1.0 + kHp
        hpB0 = 1.0 / hpDen
        hpA1 = (kHp - 1.0) / hpDen

        smoothCoeff = 1.0 - exp(-1.0 / (PARAM_SMOOTH_SECONDS * sampleRateHz))
        reset()
    }

    fun setParameters(delayMicros: Double, strength: Double, immediate: Boolean = false) {
        val clampedDelayUs = delayMicros.coerceIn(MIN_DELAY_MICROS, MAX_DELAY_MICROS)
        val clampedGain = strength.coerceIn(MIN_STRENGTH, MAX_STRENGTH)
        val samples = (clampedDelayUs * 1e-6 * sampleRateHz).coerceIn(1.0, (RING_SIZE - 4).toDouble())

        targetDelaySamples = samples
        targetGain = clampedGain
        if (immediate) {
            currentDelaySamples = samples
            currentGain = clampedGain
        }
    }

    fun reset() {
        ringL.fill(0.0)
        ringR.fill(0.0)
        writeIndex = 0
        rLpX1 = 0.0
        rLpY1 = 0.0
        rHpX1 = 0.0
        rHpY1 = 0.0
        lLpX1 = 0.0
        lLpY1 = 0.0
        lHpX1 = 0.0
        lHpY1 = 0.0
    }

    /**
     * Processes [frameCount] interleaved stereo float frames (`[L0, R0, L1, R1, ...]`) in-place.
     * Strictly allocation-free for real-time audio thread execution.
     */
    fun processStereoInterleaved(interleaved: FloatArray, frameCount: Int) {
        val totalFloats = frameCount * 2
        if (totalFloats <= 0 || totalFloats > interleaved.size) return

        var idx = 0
        val lB0 = lpB0
        val lA1 = lpA1
        val hB0 = hpB0
        val hA1 = hpA1
        val sm = smoothCoeff

        while (idx < totalFloats) {
            // Smooth parameter transitions to eliminate zipper noise while dragging calibration sliders
            currentDelaySamples += (targetDelaySamples - currentDelaySamples) * sm
            currentGain += (targetGain - currentGain) * sm

            val d = currentDelaySamples
            val g = currentGain

            // Read delayed recursive outputs R_out[n - d] and L_out[n - d] with fractional interpolation
            val delayedR = readFractional(ringR, writeIndex, d)
            val delayedL = readFractional(ringL, writeIndex, d)

            // Band-limit R_out[n - d]: 1st-order LPF (4.8 kHz) -> 1st-order HPF (165 Hz)
            var rLp = lB0 * (delayedR + rLpX1) - lA1 * rLpY1
            if (abs(rLp) < DENORMAL_EPS) rLp = 0.0
            rLpX1 = delayedR
            rLpY1 = rLp

            var rBand = hB0 * (rLp - rHpX1) - hA1 * rHpY1
            if (abs(rBand) < DENORMAL_EPS) rBand = 0.0
            rHpX1 = rLp
            rHpY1 = rBand

            // Band-limit L_out[n - d]: 1st-order LPF (4.8 kHz) -> 1st-order HPF (165 Hz)
            var lLp = lB0 * (delayedL + lLpX1) - lA1 * lLpY1
            if (abs(lLp) < DENORMAL_EPS) lLp = 0.0
            lLpX1 = delayedL
            lLpY1 = lLp

            var lBand = hB0 * (lLp - lHpX1) - hA1 * lHpY1
            if (abs(lBand) < DENORMAL_EPS) lBand = 0.0
            lHpX1 = lLp
            lHpY1 = lBand

            val inL = interleaved[idx].toDouble()
            val inR = interleaved[idx + 1].toDouble()

            val outL = (inL - g * rBand).coerceIn(-FEEDBACK_SAFETY_CLAMP, FEEDBACK_SAFETY_CLAMP)
            val outR = (inR - g * lBand).coerceIn(-FEEDBACK_SAFETY_CLAMP, FEEDBACK_SAFETY_CLAMP)

            ringL[writeIndex] = outL
            ringR[writeIndex] = outR
            writeIndex = (writeIndex + 1) and RING_MASK

            // Gentle headroom compensation + smooth C1 soft limiter to prevent feedback clipping
            val headroom = 1.0 / (1.0 + 0.25 * g)
            interleaved[idx] = softLimit(outL * headroom).toFloat()
            interleaved[idx + 1] = softLimit(outR * headroom).toFloat()
            idx += 2
        }
    }

    private fun readFractional(ring: DoubleArray, writeIdx: Int, delaySamples: Double): Double {
        val intDelay = floor(delaySamples).toInt()
        val frac = delaySamples - intDelay

        if (intDelay >= 2) {
            // 4-point cubic Hermite interpolation over strictly past samples:
            // y_m1 = n - (intDelay - 1), y0 = n - intDelay, y1 = n - (intDelay + 1), y2 = n - (intDelay + 2)
            val ym1 = ring[(writeIdx - intDelay + 1) and RING_MASK]
            val y0 = ring[(writeIdx - intDelay) and RING_MASK]
            val y1 = ring[(writeIdx - intDelay - 1) and RING_MASK]
            val y2 = ring[(writeIdx - intDelay - 2) and RING_MASK]

            val c0 = y0
            val c1 = 0.5 * (y1 - ym1)
            val c2 = ym1 - 2.5 * y0 + 2.0 * y1 - 0.5 * y2
            val c3 = 0.5 * (y2 - ym1) + 1.5 * (y0 - y1)
            return ((c3 * frac + c2) * frac + c1) * frac + c0
        }

        // Linear fallback for extremely low sample rates where delay < 2 samples
        val safeInt = intDelay.coerceAtLeast(1)
        val y0 = ring[(writeIdx - safeInt) and RING_MASK]
        val y1 = ring[(writeIdx - safeInt - 1) and RING_MASK]
        return y0 + (y1 - y0) * frac
    }

    private fun softLimit(x: Double): Double {
        val ax = abs(x)
        if (ax <= LIMITER_KNEE) return x
        val excess = (ax - LIMITER_KNEE) / LIMITER_HEADROOM
        val limited = LIMITER_KNEE + LIMITER_HEADROOM * tanh(excess)
        return if (x >= 0.0) limited else -limited
    }
}
