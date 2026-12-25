package org.polyfrost.soundrange.client

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

data class ProjectileAcousticParams(
    val enabled: Boolean = true,
    val dopplerEnabled: Boolean = true,
    val maxRange: Float = 48f,
    val volumeScale: Float = 0.40f,
    val distanceMuffling: Boolean = true,
    val mufflingStrength: Float = 0.75f,
    val distantReverb: Boolean = true,
    val reverbStrength: Float = 0.75f,
    val blockOcclusion: Boolean = true,
)

data class ProjectileAcousticState(
    val audible: Boolean,
    val gain: Float,
    val pitch: Float,
    val gainHF: Float,
    val reverbSend: Float,
)

object ProjectileAcoustics {
    // Real-world speed of sound in air at 20°C (1 Minecraft block = 1 meter).
    const val SPEED_OF_SOUND_MPS = 343.0
    private const val MIN_DOPPLER_PITCH = 0.68
    private const val MAX_DOPPLER_PITCH = 1.45

    /**
     * Computes the exact classical acoustic Doppler pitch factor c / (c + v_rel),
     * where v_rel is the relative velocity of the projectile along the unit vector from listener to projectile
     * (negative when approaching -> pitch rises; positive when receding -> pitch drops).
     */
    @JvmStatic
    fun computeDopplerFactor(
        listenerX: Double,
        listenerY: Double,
        listenerZ: Double,
        listenerVx: Double,
        listenerVy: Double,
        listenerVz: Double,
        projX: Double,
        projY: Double,
        projZ: Double,
        projVx: Double,
        projVy: Double,
        projVz: Double,
    ): Double {
        val dx = projX - listenerX
        val dy = projY - listenerY
        val dz = projZ - listenerZ
        val dist = sqrt(dx * dx + dy * dy + dz * dz)
        if (dist < 0.05) return 1.0

        val invDist = 1.0 / dist
        val relVx = projVx - listenerVx
        val relVy = projVy - listenerVy
        val relVz = projVz - listenerVz

        val radialVel = (relVx * dx + relVy * dy + relVz * dz) * invDist
        val denom = (SPEED_OF_SOUND_MPS + radialVel).coerceAtLeast(SPEED_OF_SOUND_MPS * 0.5)
        return (SPEED_OF_SOUND_MPS / denom).coerceIn(MIN_DOPPLER_PITCH, MAX_DOPPLER_PITCH)
    }

    @JvmStatic
    fun evaluate(
        kind: ProjectileKind,
        listenerX: Double,
        listenerY: Double,
        listenerZ: Double,
        listenerVx: Double,
        listenerVy: Double,
        listenerVz: Double,
        projX: Double,
        projY: Double,
        projZ: Double,
        projVx: Double,
        projVy: Double,
        projVz: Double,
        occlusionBlocks: Double,
        categoryVolume: Float,
        params: ProjectileAcousticParams,
    ): ProjectileAcousticState {
        if (!params.enabled || params.volumeScale <= 0f || categoryVolume <= 0f) {
            return ProjectileAcousticState(false, 0f, 1f, 1f, 0f)
        }

        val speed = sqrt(projVx * projVx + projVy * projVy + projVz * projVz)
        if (!speed.isFinite() || speed < kind.minActiveSpeedBps) {
            return ProjectileAcousticState(false, 0f, 1f, 1f, 0f)
        }
        if (kind == ProjectileKind.FALLING_TNT && projVy > -4.0) {
            return ProjectileAcousticState(false, 0f, 1f, 1f, 0f)
        }

        val dx = projX - listenerX
        val dy = projY - listenerY
        val dz = projZ - listenerZ
        val distance = sqrt(dx * dx + dy * dy + dz * dz)
        val maxRange = params.maxRange.toDouble().coerceAtLeast(16.0)
        if (!distance.isFinite() || distance >= maxRange) {
            return ProjectileAcousticState(false, 0f, 1f, 1f, 0f)
        }

        // Fast arrows carry higher-frequency fletching shear and cover ground quickly, so give them
        // a slightly broader acoustic presence curve and gentler mid-range LPF so they are heard earlier.
        val refDistance = if (kind == ProjectileKind.ARROW) 6.5 else 4.0
        val rolloffExp = if (kind == ProjectileKind.ARROW) 0.66 else 0.78
        val midCutoffHz = if (kind == ProjectileKind.ARROW) 2100.0 else 1350.0
        val farCutoffHz = if (kind == ProjectileKind.ARROW) 620.0 else 380.0

        val attenuation = SoundRangeEngine.perceptualDistanceAttenuation(distance, refDistance, maxRange, rolloffExp)

        val speedRatio = (speed / kind.nominalSpeedBps).coerceIn(0.25, 1.65)
        val speedGain = speedRatio.pow(0.60).coerceIn(0.30, 1.25)
        val speedPitch = (0.88 + 0.16 * speedRatio).coerceIn(0.84, 1.18)

        val doppler = if (params.dopplerEnabled) {
            computeDopplerFactor(
                listenerX, listenerY, listenerZ,
                listenerVx, listenerVy, listenerVz,
                projX, projY, projZ,
                projVx, projVy, projVz,
            )
        } else {
            1.0
        }

        val rawOcc = if (params.blockOcclusion) occlusionBlocks.coerceAtLeast(0.0) else 0.0
        val effectiveOcc = if (rawOcc > 0.0) ln(1.0 + rawOcc * 1.15).coerceAtMost(2.2) else 0.0
        val occGain = if (effectiveOcc > 0.0) 0.83.pow(effectiveOcc) else 1.0

        val gainHF = SoundRangeEngine.computeLowPassGainHF(
            distance = distance,
            lpfStartDistance = 6.0,
            midRefDistance = (maxRange * 0.48).coerceAtLeast(16.0),
            maxDistance = maxRange,
            midCutoffHz = midCutoffHz,
            farCutoffHz = farCutoffHz,
            effectiveOcclusion = effectiveOcc,
            enabled = params.distanceMuffling,
            strength = params.mufflingStrength,
        )

        val makeup = 1.0 + (1.0 - gainHF.toDouble()) * 0.25
        val finalGain = (kind.baseGain * params.volumeScale * categoryVolume * speedGain * attenuation * occGain * makeup)
            .toFloat()
            .coerceIn(0f, 1f)

        val reverbSend = SoundRangeEngine.computeReverbSend(
            distance = distance,
            reverbStartDist = 8.0,
            maxDistance = maxRange,
            maxReverbSend = 0.45,
            enabled = params.distantReverb,
            strength = params.reverbStrength,
        )

        val finalPitch = (speedPitch * doppler).toFloat().coerceIn(0.55f, 1.75f)
        return ProjectileAcousticState(
            audible = finalGain > 0.0006f,
            gain = finalGain,
            pitch = finalPitch,
            gainHF = gainHF,
            reverbSend = reverbSend,
        )
    }
}
