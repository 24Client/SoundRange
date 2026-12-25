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
    val mufflingStrength: Float = 0.80f,
    val blockOcclusion: Boolean = true,
    val footstepRange: Float = 38f,
    val footstepBoost: Float = 1.5f,
    val combatRange: Float = 64f,
    val localActionRange: Float = 38f,
    val loudRange: Float = 200f,
    val distantPearlFloor: Float = 0.15f,
)

data class AcousticResult(
    val managed: Boolean,
    val audible: Boolean,
    val gain: Float,
    val gainHF: Float,
    val maxDistance: Float,
)

object SoundRangeEngine {
    // OpenAL Soft's 1-pole EFX low-pass filter references AL_LOWPASS_GAINHF at 5000 Hz.
    private const val EFX_REFERENCE_HZ = 5000.0
    private const val CLEAR_CUTOFF_HZ = 18000.0
    private const val STRENGTH_TOP_HZ = 10000.0
    private const val MIN_CUTOFF_HZ = 45.0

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
            return AcousticResult(managed = false, audible = baseVolume > 0f, gain = baseVolume, gainHF = 1f, maxDistance = 16f)
        }
        if (baseVolume <= 0f) {
            return AcousticResult(managed = true, audible = false, gain = 0f, gainHF = 1f, maxDistance = 16f)
        }

        val safeDist = distance.coerceAtLeast(0.0)
        val safeOcclusion = if (params.blockOcclusion) occlusionBlocks.coerceIn(0.0, SoundOcclusion.MAX_OCCLUSION_SCORE) else 0.0

        // Keep the player's own footsteps, block placing/breaking, eating/drinking, and own pearls crisp & vanilla
        if ((profile.tier == SoundTier.FOOTSTEPS || profile.tier == SoundTier.LOCAL_ACTION) &&
            horizontalDistanceToLocalPlayer <= SELF_HORIZ_RADIUS &&
            safeDist <= SELF_3D_RADIUS
        ) {
            return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, maxDistance = 16f)
        }
        if (profile.isEnderPearl && safeDist <= PEARL_SELF_RADIUS) {
            return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, maxDistance = 16f)
        }

        val maxDistance: Double
        val refDistance: Double
        val rolloffRate: Double
        val lpfStartDist: Double
        val midRefDist: Double
        val midCutoffHz: Double
        val farCutoffHz: Double

        when (profile.tier) {
            SoundTier.MAP_WIDE -> {
                maxDistance = params.loudRange.toDouble().coerceAtLeast(32.0)
                refDistance = 8.0
                rolloffRate = 0.032
                lpfStartDist = 10.0
                midRefDist = 48.0
                midCutoffHz = 480.0
                farCutoffHz = 75.0
            }
            SoundTier.LOUD_COMBAT -> {
                maxDistance = params.combatRange.toDouble().coerceAtLeast(16.0)
                refDistance = 3.5
                rolloffRate = 0.085
                lpfStartDist = 6.0
                midRefDist = 20.0
                midCutoffHz = 560.0
                farCutoffHz = 95.0
            }
            SoundTier.FOOTSTEPS -> {
                maxDistance = params.footstepRange.toDouble().coerceAtLeast(16.0)
                refDistance = 2.0
                rolloffRate = 0.145
                lpfStartDist = 4.5
                midRefDist = 16.0
                midCutoffHz = 480.0
                farCutoffHz = 105.0
            }
            SoundTier.LOCAL_ACTION -> {
                maxDistance = params.localActionRange.toDouble().coerceAtLeast(16.0)
                refDistance = 2.5
                rolloffRate = 0.140
                lpfStartDist = 5.0
                midRefDist = 16.0
                midCutoffHz = 500.0
                farCutoffHz = 110.0
            }
            SoundTier.EXEMPT -> {
                return AcousticResult(managed = false, audible = true, gain = baseVolume, gainHF = 1f, maxDistance = 16f)
            }
        }

        if (!profile.isEnderPearl && safeDist >= maxDistance) {
            return AcousticResult(managed = true, audible = false, gain = 0f, gainHF = 1f, maxDistance = maxDistance.toFloat())
        }

        // Shifted inverse-distance curve: strictly monotonically decreasing (1/r feel) with clean zero at maxDistance.
        var attenuation = shiftedInverseAttenuation(safeDist, refDistance, maxDistance, rolloffRate)
        if (profile.isEnderPearl) {
            val floor = params.distantPearlFloor.toDouble().coerceIn(0.0, 0.5)
            attenuation = floor + (1.0 - floor) * attenuation
        }

        // Apply gentle volume damping when passing through solid floors or walls (never fully mutes).
        val occlusionGainFactor = if (safeOcclusion > 0.0) {
            0.74.pow(safeOcclusion)
        } else {
            1.0
        }

        // Uniform boost on remote footsteps so gain remains strictly monotonic with distance (close is always louder).
        val effectiveBaseGain = if (profile.tier == SoundTier.FOOTSTEPS) {
            min(baseVolume.toDouble() * params.footstepBoost.toDouble().coerceIn(1.0, 3.0), 1.0)
        } else {
            baseVolume.toDouble().coerceIn(0.0, 1.0)
        }

        val finalGain = (effectiveBaseGain * attenuation * occlusionGainFactor).toFloat().coerceIn(0f, 1f)
        val gainHF = computeLowPassGainHF(
            distance = safeDist,
            lpfStartDistance = lpfStartDist,
            midRefDistance = midRefDist,
            maxDistance = maxDistance,
            midCutoffHz = midCutoffHz,
            farCutoffHz = farCutoffHz,
            occlusionBlocks = safeOcclusion,
            enabled = params.distanceMuffling,
            strength = params.mufflingStrength,
        )

        return AcousticResult(
            managed = true,
            audible = finalGain > 0.0004f,
            gain = finalGain,
            gainHF = gainHF,
            maxDistance = maxDistance.toFloat(),
        )
    }

    @JvmStatic
    fun shiftedInverseAttenuation(
        distance: Double,
        refDistance: Double,
        maxDistance: Double,
        rolloffRate: Double,
    ): Double {
        if (distance <= refDistance) return 1.0
        if (distance >= maxDistance || maxDistance <= refDistance) return 0.0

        val rawAtDist = 1.0 / (1.0 + rolloffRate * (distance - refDistance))
        val rawAtMax = 1.0 / (1.0 + rolloffRate * (maxDistance - refDistance))
        return ((rawAtDist - rawAtMax) / (1.0 - rawAtMax)).coerceIn(0.0, 1.0)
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
        return ratio.toFloat().coerceIn(0.003f, 1.0f)
    }

    @JvmStatic
    fun computeLowPassGainHF(
        distance: Double,
        lpfStartDistance: Double,
        midRefDistance: Double,
        maxDistance: Double,
        midCutoffHz: Double,
        farCutoffHz: Double,
        occlusionBlocks: Double,
        enabled: Boolean,
        strength: Float,
    ): Float {
        val clampedStrength = strength.toDouble().coerceIn(0.0, 1.0)
        val hasDistanceMuffle = enabled && clampedStrength > 0.0 && distance > lpfStartDistance && maxDistance > lpfStartDistance
        val hasOcclusion = occlusionBlocks > 0.0

        if (!hasDistanceMuffle && !hasOcclusion) {
            return 1.0f
        }

        // Start from clear frequency and apply distance cutoff curve in log-Hz space (perceptual octaves).
        var cutoffHz = CLEAR_CUTOFF_HZ

        if (hasDistanceMuffle) {
            val effectiveMid = midRefDistance.coerceIn(lpfStartDistance + 1.0, maxDistance)
            val fullStrengthCutoff = if (distance <= effectiveMid) {
                val u = ((distance - lpfStartDistance) / (effectiveMid - lpfStartDistance)).coerceIn(0.0, 1.0)
                // Smooth perceptual transition from clear (~9000 Hz) down to clearly muffled at midRef (16 blocks)
                logLerp(9000.0, midCutoffHz, u.pow(0.85))
            } else {
                val u = ((distance - effectiveMid) / (maxDistance - effectiveMid).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                logLerp(midCutoffHz, farCutoffHz, u)
            }
            cutoffHz = logLerp(STRENGTH_TOP_HZ, fullStrengthCutoff, clampedStrength)
        }

        // Solid floors/walls strongly muffle high frequencies even at close distances.
        if (hasOcclusion) {
            val occStrength = if (enabled) clampedStrength.coerceAtLeast(0.5) else 0.75
            val occludedMaxCutoff = 2200.0 * 0.24.pow(occlusionBlocks * occStrength)
            cutoffHz = min(cutoffHz, occludedMaxCutoff)
        }

        return cutoffHzToGainHF(cutoffHz)
    }

    private fun logLerp(a: Double, b: Double, t: Double): Double {
        val clampedT = t.coerceIn(0.0, 1.0)
        return exp(ln(a) + (ln(b) - ln(a)) * clampedT)
    }
}
