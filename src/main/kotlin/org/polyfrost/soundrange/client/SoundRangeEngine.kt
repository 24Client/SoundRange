package org.polyfrost.soundrange.client

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

enum class SoundTier {
    MAP_WIDE,
    LOUD_COMBAT,
    FOOTSTEPS,
    LOCAL_ACTION,
    EXEMPT,
}

data class SoundProfile(
    val tier: SoundTier,
    val isEnderPearl: Boolean = false,
)

data class AcousticParams(
    val enabled: Boolean = true,
    val distanceMuffling: Boolean = true,
    val mufflingStrength: Float = 0.75f,
    val distantReverb: Boolean = true,
    val reverbStrength: Float = 0.75f,
    val blockOcclusion: Boolean = true,
    val footstepRange: Float = 44f,
    val footstepBoost: Float = 1.6f,
    val combatRange: Float = 72f,
    val localActionRange: Float = 44f,
    val loudRange: Float = 220f,
    val distantPearlFloor: Float = 0.15f,
)

data class AcousticResult(
    val managed: Boolean,
    val audible: Boolean,
    val gain: Float,
    val gainHF: Float,
    val reverbSend: Float,
    val maxDistance: Float,
)

object SoundRangeEngine {
    // OpenAL Soft's 1-pole EFX low-pass filter references AL_LOWPASS_GAINHF at 5000 Hz.
    private const val EFX_REFERENCE_HZ = 5000.0
    private const val CLEAR_CUTOFF_HZ = 18000.0
    private const val STRENGTH_TOP_HZ = 8000.0
    private const val MIN_CUTOFF_HZ = 120.0

    private const val SELF_HORIZ_RADIUS = 2.5
    private const val SELF_3D_RADIUS = 3.5
    private const val PEARL_SELF_RADIUS = 1.5

    private val MAP_WIDE_SOUNDS = setOf(
        "random.explode",
        "ambient.weather.thunder",
        "mob.enderdragon.growl",
        "mob.enderdragon.end",
        "mob.enderdragon.wings",
        "mob.wither.death",
        "mob.wither.spawn",
        "portal.travel",
    )

    private val LOUD_COMBAT_SOUNDS = setOf(
        "mob.ghast.fireball",
        "mob.ghast.charge",
        "mob.ghast.moan",
        "mob.ghast.scream",
        "game.tnt.primed",
        "creeper.primed",
        "random.bow",
        "random.bowhit",
        "random.glass",
        "random.anvil_land",
        "random.anvil_use",
        "random.anvil_break",
        "random.splash",
        "random.fizz",
        "game.player.hurt.fall.big",
        "game.neutral.hurt.fall.big",
        "game.hostile.hurt.fall.big",
        "mob.irongolem.hit",
        "mob.irongolem.death",
        "mob.irongolem.throw",
        "mob.irongolem.walk",
        "mob.silverfish.say",
        "mob.silverfish.hit",
        "mob.silverfish.kill",
        "mob.silverfish.step",
        "mob.blaze.hit",
        "mob.blaze.death",
        "mob.blaze.breathe",
        "fireworks.launch",
        "fireworks.blast",
        "fireworks.blast_far",
        "fireworks.largeBlast",
        "fireworks.largeBlast_far",
        "fireworks.twinkle",
        "fireworks.twinkle_far",
    ).map { it.lowercase(Locale.ROOT) }.toSet()

    private val EXTRA_FOOTSTEP_SOUNDS = setOf(
        "game.player.swim",
        "game.player.swim.splash",
        "game.player.hurt.fall.small",
        "game.neutral.hurt.fall.small",
        "game.hostile.hurt.fall.small",
    )

    private val LOCAL_ACTION_SOUNDS = setOf(
        "game.player.hurt",
        "game.player.die",
        "game.neutral.hurt",
        "game.neutral.die",
        "random.drink",
        "random.eat",
        "random.burp",
        "random.chestopen",
        "random.chestclosed",
        "random.door_open",
        "random.door_close",
        "tile.piston.in",
        "tile.piston.out",
        "random.break",
    )

    private val EXEMPT_PREFIXES = listOf(
        "gui.",
        "music.",
        "records.",
        "note.",
        "mob.villager.",
        "ambient.cave.",
    )

    private val EXEMPT_EXACT = setOf(
        "random.pop",
        "random.orb",
        "random.levelup",
        "random.click",
        "random.successful_hit",
        "fire.fire",
        "liquid.water",
        "liquid.lava",
        "portal.portal",
        "portal.trigger",
    )

    @JvmStatic
    fun normalizeSoundId(rawId: String?): String {
        if (rawId.isNullOrBlank()) return ""
        val trimmed = rawId.trim().lowercase(Locale.ROOT)
        val colonIdx = trimmed.indexOf(':')
        return if (colonIdx >= 0) trimmed.substring(colonIdx + 1) else trimmed
    }

    @JvmStatic
    fun classify(rawSoundId: String?): SoundProfile {
        val id = normalizeSoundId(rawSoundId)
        if (id.isEmpty()) return SoundProfile(SoundTier.EXEMPT)

        if (id in EXEMPT_EXACT || EXEMPT_PREFIXES.any { id.startsWith(it) }) {
            return SoundProfile(SoundTier.EXEMPT)
        }
        if (id == "mob.endermen.portal") {
            return SoundProfile(SoundTier.MAP_WIDE, isEnderPearl = true)
        }
        if (id in MAP_WIDE_SOUNDS) {
            return SoundProfile(SoundTier.MAP_WIDE)
        }
        if (id in LOUD_COMBAT_SOUNDS) {
            return SoundProfile(SoundTier.LOUD_COMBAT)
        }
        if (id.startsWith("step.") || id in EXTRA_FOOTSTEP_SOUNDS) {
            return SoundProfile(SoundTier.FOOTSTEPS)
        }
        if (id.startsWith("dig.") || id in LOCAL_ACTION_SOUNDS) {
            return SoundProfile(SoundTier.LOCAL_ACTION)
        }
        return SoundProfile(SoundTier.EXEMPT)
    }

    @JvmStatic
    fun computeAcoustics(
        profile: SoundProfile,
        distance: Double,
        horizontalDistanceToLocalPlayer: Double,
        baseVolume: Float,
        params: AcousticParams,
        occlusionBlocks: Double = 0.0,
    ): AcousticResult {
        if (!params.enabled || profile.tier == SoundTier.EXEMPT) {
            return AcousticResult(managed = false, audible = baseVolume > 0f, gain = baseVolume, gainHF = 1f, reverbSend = 0f, maxDistance = 16f)
        }
        if (baseVolume <= 0f) {
            return AcousticResult(managed = true, audible = false, gain = 0f, gainHF = 1f, reverbSend = 0f, maxDistance = 16f)
        }

        val safeDist = distance.coerceAtLeast(0.0)
        // Compress raw occlusion logarithmically so a single floor or wall hit diagonally never crushes loudness.
        val rawOcclusion = if (params.blockOcclusion) occlusionBlocks.coerceAtLeast(0.0) else 0.0
        val effectiveOcclusion = if (rawOcclusion > 0.0) ln(1.0 + rawOcclusion * 1.15).coerceAtMost(2.2) else 0.0

        // Keep the player's own footsteps, block placing/breaking, drinking/eating, and own pearls crisp & vanilla
        if ((profile.tier == SoundTier.FOOTSTEPS || profile.tier == SoundTier.LOCAL_ACTION) &&
            horizontalDistanceToLocalPlayer <= SELF_HORIZ_RADIUS &&
            safeDist <= SELF_3D_RADIUS
        ) {
            return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, reverbSend = 0f, maxDistance = 16f)
        }
        if (profile.isEnderPearl && safeDist <= PEARL_SELF_RADIUS) {
            return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, reverbSend = 0f, maxDistance = 16f)
        }

        val maxDistance: Double
        val refDistance: Double
        val rolloffExponent: Double
        val lpfStartDist: Double
        val midRefDist: Double
        val midCutoffHz: Double
        val farCutoffHz: Double
        val reverbStartDist: Double
        val maxReverbSend: Double

        when (profile.tier) {
            SoundTier.MAP_WIDE -> {
                maxDistance = params.loudRange.toDouble().coerceAtLeast(32.0)
                refDistance = 10.0
                rolloffExponent = 0.78
                lpfStartDist = 14.0
                midRefDist = 64.0
                midCutoffHz = 750.0
                farCutoffHz = 150.0
                reverbStartDist = 16.0
                maxReverbSend = 0.78
            }
            SoundTier.LOUD_COMBAT -> {
                maxDistance = params.combatRange.toDouble().coerceAtLeast(16.0)
                refDistance = 5.0
                rolloffExponent = 0.78
                lpfStartDist = 8.0
                midRefDist = 24.0
                midCutoffHz = 1050.0
                farCutoffHz = 280.0
                reverbStartDist = 10.0
                maxReverbSend = 0.48
            }
            SoundTier.FOOTSTEPS -> {
                maxDistance = params.footstepRange.toDouble().coerceAtLeast(16.0)
                refDistance = 4.5
                rolloffExponent = 0.76
                lpfStartDist = 6.0
                midRefDist = 16.0
                midCutoffHz = 1100.0
                farCutoffHz = 320.0
                reverbStartDist = 8.0
                maxReverbSend = 0.40
            }
            SoundTier.LOCAL_ACTION -> {
                maxDistance = params.localActionRange.toDouble().coerceAtLeast(16.0)
                refDistance = 4.5
                rolloffExponent = 0.78
                lpfStartDist = 6.0
                midRefDist = 16.0
                midCutoffHz = 1150.0
                farCutoffHz = 340.0
                reverbStartDist = 8.0
                maxReverbSend = 0.40
            }
            SoundTier.EXEMPT -> {
                return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, reverbSend = 0f, maxDistance = 16f)
            }
        }

        if (!profile.isEnderPearl && safeDist >= maxDistance) {
            return AcousticResult(managed = true, audible = false, gain = 0f, gainHF = 1f, reverbSend = 0f, maxDistance = maxDistance.toFloat())
        }

        // Perceptual inverse-distance law (1 / (d / ref)^p) with a smooth fade-out tail only near maxDistance.
        var attenuation = perceptualDistanceAttenuation(safeDist, refDistance, maxDistance, rolloffExponent)
        if (profile.isEnderPearl) {
            val floor = params.distantPearlFloor.toDouble().coerceIn(0.0, 0.5)
            attenuation = floor + (1.0 - floor) * attenuation
        }

        // Gentle volume damping through floors/walls (~83% for 1 block, ~69% for thick cover) so nearby occluded players remain clearly audible.
        val occlusionGainFactor = if (effectiveOcclusion > 0.0) {
            0.83.pow(effectiveOcclusion)
        } else {
            1.0
        }

        val gainHF = computeLowPassGainHF(
            distance = safeDist,
            lpfStartDistance = lpfStartDist,
            midRefDistance = midRefDist,
            maxDistance = maxDistance,
            midCutoffHz = midCutoffHz,
            farCutoffHz = farCutoffHz,
            effectiveOcclusion = effectiveOcclusion,
            enabled = params.distanceMuffling,
            strength = params.mufflingStrength,
        )

        // Compensate gently for broadband energy lost to low-pass filtering so tone shifts without crushing audibility.
        val lpfMakeupGain = 1.0 + (1.0 - gainHF.toDouble()) * 0.28

        val effectiveBaseGain = if (profile.tier == SoundTier.FOOTSTEPS) {
            min(baseVolume.toDouble() * params.footstepBoost.toDouble().coerceIn(1.0, 3.0), 1.0)
        } else {
            baseVolume.toDouble().coerceIn(0.0, 1.0)
        }

        val finalGain = (effectiveBaseGain * attenuation * occlusionGainFactor * lpfMakeupGain).toFloat().coerceIn(0f, 1f)

        val reverbSend = computeReverbSend(
            distance = safeDist,
            reverbStartDist = reverbStartDist,
            maxDistance = maxDistance,
            maxReverbSend = maxReverbSend,
            enabled = params.distantReverb,
            strength = params.reverbStrength,
        )

        return AcousticResult(
            managed = true,
            audible = finalGain > 0.0004f,
            gain = finalGain,
            gainHF = gainHF,
            reverbSend = reverbSend,
            maxDistance = maxDistance.toFloat(),
        )
    }

    /**
     * Real-world perceptual inverse-distance decay (1 / (d / ref)^p) multiplied by a smooth
     * fade-out window in the final 25% of maxDistance so sounds stay clearly audible through
     * mid-to-far range and fade smoothly to 0 at maxDistance without a hard cutoff.
     */
    @JvmStatic
    fun perceptualDistanceAttenuation(
        distance: Double,
        refDistance: Double,
        maxDistance: Double,
        rolloffExponent: Double,
    ): Double {
        if (distance <= refDistance) return 1.0
        if (distance >= maxDistance || maxDistance <= refDistance) return 0.0

        val baseDecay = (refDistance / distance).pow(rolloffExponent)
        val fadeStart = refDistance + (maxDistance - refDistance) * 0.72
        if (distance <= fadeStart) {
            return baseDecay.coerceIn(0.0, 1.0)
        }
        val u = ((distance - fadeStart) / (maxDistance - fadeStart)).coerceIn(0.0, 1.0)
        // Smoothstep tail from 1 -> 0 over the final 28% of range
        val tail = 1.0 - (u * u * (3.0 - 2.0 * u))
        return (baseDecay * tail).coerceIn(0.0, 1.0)
    }

    /**
     * Converts a target -3 dB low-pass cutoff frequency (Hz) into OpenAL Soft's AL_LOWPASS_GAINHF
     * parameter (1-pole filter referenced at 5000 Hz): g_hf = fc / sqrt(fc^2 + 5000^2).
     */
    @JvmStatic
    fun cutoffHzToGainHF(cutoffHz: Double): Float {
        if (cutoffHz >= CLEAR_CUTOFF_HZ) return 1.0f
        val clamped = cutoffHz.coerceIn(MIN_CUTOFF_HZ, CLEAR_CUTOFF_HZ)
        val ratio = clamped / sqrt(clamped * clamped + EFX_REFERENCE_HZ * EFX_REFERENCE_HZ)
        return ratio.toFloat().coerceIn(0.02f, 1.0f)
    }

    @JvmStatic
    fun computeLowPassGainHF(
        distance: Double,
        lpfStartDistance: Double,
        midRefDistance: Double,
        maxDistance: Double,
        midCutoffHz: Double,
        farCutoffHz: Double,
        effectiveOcclusion: Double,
        enabled: Boolean,
        strength: Float,
    ): Float {
        val clampedStrength = strength.toDouble().coerceIn(0.0, 1.0)
        val hasDistanceMuffle = enabled && clampedStrength > 0.0 && distance > lpfStartDistance && maxDistance > lpfStartDistance
        val hasOcclusion = effectiveOcclusion > 0.0

        if (!hasDistanceMuffle && !hasOcclusion) {
            return 1.0f
        }

        var cutoffHz = CLEAR_CUTOFF_HZ

        if (hasDistanceMuffle) {
            val effectiveMid = midRefDistance.coerceIn(lpfStartDistance + 1.0, maxDistance)
            val fullStrengthCutoff = if (distance <= effectiveMid) {
                val u = ((distance - lpfStartDistance) / (effectiveMid - lpfStartDistance)).coerceIn(0.0, 1.0)
                logLerp(10000.0, midCutoffHz, u.pow(0.9))
            } else {
                val u = ((distance - effectiveMid) / (maxDistance - effectiveMid).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                logLerp(midCutoffHz, farCutoffHz, u)
            }
            cutoffHz = logLerp(STRENGTH_TOP_HZ, fullStrengthCutoff, clampedStrength)
        }

        // Solid floors/walls warm-muffle high frequencies without making close sounds feel underwater (~1100 Hz for 1 wall/floor).
        if (hasOcclusion) {
            val occStrength = if (enabled) clampedStrength.coerceIn(0.35, 1.0) else 0.70
            val occludedMaxCutoff = 2800.0 * 0.42.pow(effectiveOcclusion * occStrength)
            cutoffHz = min(cutoffHz, occludedMaxCutoff)
        }

        return cutoffHzToGainHF(cutoffHz)
    }

    /**
     * Direct-to-Reverberant Ratio (D/R) cue: 0% wet up close so nearby sounds stay tight and crisp,
     * ramping smoothly into a warm open-air reverb tail with distance so the brain subconsciously
     * perceives depth and outdoor space even while the sound stays easy to hear.
     */
    @JvmStatic
    fun computeReverbSend(
        distance: Double,
        reverbStartDist: Double,
        maxDistance: Double,
        maxReverbSend: Double,
        enabled: Boolean,
        strength: Float,
    ): Float {
        val clampedStrength = strength.toDouble().coerceIn(0.0, 1.0)
        if (!enabled || clampedStrength <= 0.0 || distance <= reverbStartDist || maxDistance <= reverbStartDist) {
            return 0.0f
        }
        val t = ((distance - reverbStartDist) / (maxDistance - reverbStartDist)).coerceIn(0.0, 1.0)
        // Mild square-root ramp so 16-30m already carries a natural subtle outdoor tail
        return (maxReverbSend * t.pow(0.75) * clampedStrength).toFloat().coerceIn(0.0f, 0.90f)
    }

    private fun logLerp(a: Double, b: Double, t: Double): Double {
        val clampedT = t.coerceIn(0.0, 1.0)
        return exp(ln(a) + (ln(b) - ln(a)) * clampedT)
    }
}
