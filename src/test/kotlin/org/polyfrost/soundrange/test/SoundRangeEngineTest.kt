package org.polyfrost.soundrange.test

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.polyfrost.soundrange.client.AcousticParams
import org.polyfrost.soundrange.client.DistantExplosionTracker
import org.polyfrost.soundrange.client.RemoteActionKind
import org.polyfrost.soundrange.client.RemoteActionTracker
import org.polyfrost.soundrange.client.RemoteFootstepTracker
import org.polyfrost.soundrange.client.RemotePlayerMotionState
import org.polyfrost.soundrange.client.SoundRangeEngine
import org.polyfrost.soundrange.client.SoundTier
import org.polyfrost.soundrange.client.StepTrigger

class SoundRangeEngineTest {
    @BeforeEach
    fun resetTrackers() {
        RemoteFootstepTracker.reset()
        DistantExplosionTracker.reset()
        RemoteActionTracker.reset()
    }

    @Test
    fun `classifies key PvP and BedWars sounds into expected tiers`() {
        assertEquals(SoundTier.MAP_WIDE, SoundRangeEngine.classify("minecraft:random.explode").tier)
        assertFalse(SoundRangeEngine.classify("random.explode").isEnderPearl)

        val pearl = SoundRangeEngine.classify("minecraft:mob.endermen.portal")
        assertEquals(SoundTier.MAP_WIDE, pearl.tier)
        assertTrue(pearl.isEnderPearl)

        assertEquals(SoundTier.LOUD_COMBAT, SoundRangeEngine.classify("mob.ghast.fireball").tier)
        assertEquals(SoundTier.LOUD_COMBAT, SoundRangeEngine.classify("game.tnt.primed").tier)
        assertEquals(SoundTier.LOUD_COMBAT, SoundRangeEngine.classify("random.bow").tier)
        assertEquals(SoundTier.LOUD_COMBAT, SoundRangeEngine.classify("random.glass").tier)

        assertEquals(SoundTier.FOOTSTEPS, SoundRangeEngine.classify("minecraft:step.cloth").tier)
        assertEquals(SoundTier.FOOTSTEPS, SoundRangeEngine.classify("step.wood").tier)
        assertEquals(SoundTier.FOOTSTEPS, SoundRangeEngine.classify("step.ladder").tier)

        assertEquals(SoundTier.LOCAL_ACTION, SoundRangeEngine.classify("dig.cloth").tier)
        assertEquals(SoundTier.LOCAL_ACTION, SoundRangeEngine.classify("random.drink").tier)
        assertEquals(SoundTier.LOCAL_ACTION, SoundRangeEngine.classify("game.player.hurt").tier)

        // Clutter / UI / jingles stay untouched
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("gui.button.press").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("note.pling").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.pop").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.orb").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.successful_hit").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("mob.villager.idle").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("music.game").tier)
    }

    @Test
    fun `distance attenuation is strictly monotonic and 16 blocks is clearly muffled`() {
        val params = AcousticParams(mufflingStrength = 1.0f, footstepRange = 38f, footstepBoost = 1.5f)
        val profile = SoundRangeEngine.classify("step.cloth")

        // Local player's own footsteps stay vanilla
        val selfStep = SoundRangeEngine.computeAcoustics(profile, 1.62, 0.2, 0.15f, params)
        assertFalse(selfStep.managed)
        assertEquals(1.0f, selfStep.gainHF)

        val close = SoundRangeEngine.computeAcoustics(profile, 3.0, 3.0, 0.15f, params)
        val midNear = SoundRangeEngine.computeAcoustics(profile, 9.0, 9.0, 0.15f, params)
        val sixteen = SoundRangeEngine.computeAcoustics(profile, 16.0, 16.0, 0.15f, params)
        val far = SoundRangeEngine.computeAcoustics(profile, 28.0, 28.0, 0.15f, params)
        val beyond = SoundRangeEngine.computeAcoustics(profile, 45.0, 45.0, 0.15f, params)

        // Close is crystal clear and strictly louder than every farther point
        assertEquals(1.0f, close.gainHF, 0.001f)
        assertTrue(close.gain > midNear.gain, "close (${close.gain}) must be louder than midNear (${midNear.gain})")
        assertTrue(midNear.gain > sixteen.gain, "midNear (${midNear.gain}) must be louder than 16m (${sixteen.gain})")
        assertTrue(sixteen.gain > far.gain, "16m (${sixteen.gain}) must be louder than far (${far.gain})")

        // 16 blocks should be audible AND genuinely muffled (gainHF <= 0.15 at 100% strength)
        assertTrue(sixteen.audible)
        assertTrue(sixteen.gainHF <= 0.15f, "Expected strong 16m muffling, got gainHF=${sixteen.gainHF}")

        // Far (28 blocks) should be very muffled and quiet
        assertTrue(far.audible)
        assertTrue(far.gainHF < 0.06f, "Expected heavy far muffling, got gainHF=${far.gainHF}")
        assertFalse(beyond.audible)
    }

    @Test
    fun `solid floor or wall occlusion muffles and damps even close sounds`() {
        val params = AcousticParams(mufflingStrength = 0.8f, blockOcclusion = true)
        val profile = SoundRangeEngine.classify("step.wood")

        val clearLineOfSight = SoundRangeEngine.computeAcoustics(profile, 6.0, 6.0, 0.15f, params, occlusionBlocks = 0.0)
        val belowOneFloor = SoundRangeEngine.computeAcoustics(profile, 6.0, 6.0, 0.15f, params, occlusionBlocks = 1.0)
        val behindTwoBlocks = SoundRangeEngine.computeAcoustics(profile, 6.0, 6.0, 0.15f, params, occlusionBlocks = 2.0)

        assertTrue(belowOneFloor.audible)
        assertTrue(belowOneFloor.gain < clearLineOfSight.gain, "Occluded floor sound should be quieter")
        assertTrue(belowOneFloor.gainHF < 0.18f, "Player below a floor should sound noticeably muffled, got ${belowOneFloor.gainHF}")
        assertTrue(behindTwoBlocks.gainHF < belowOneFloor.gainHF, "Two solid blocks should muffle more than one")
    }

    @Test
    fun `explosions carry across map with strong progressive muffling`() {
        val params = AcousticParams(loudRange = 200f, mufflingStrength = 0.8f)
        val profile = SoundRangeEngine.classify("random.explode")

        val close = SoundRangeEngine.computeAcoustics(profile, 8.0, 8.0, 1.0f, params)
        val mid = SoundRangeEngine.computeAcoustics(profile, 80.0, 80.0, 1.0f, params)
        val far = SoundRangeEngine.computeAcoustics(profile, 160.0, 160.0, 1.0f, params)

        assertTrue(close.audible && mid.audible && far.audible)
        assertEquals(1.0f, close.gain, 0.001f)
        assertEquals(1.0f, close.gainHF, 0.001f)
        assertTrue(close.gain > mid.gain && mid.gain > far.gain)
        assertTrue(close.gainHF > mid.gainHF && mid.gainHF > far.gainHF)
        assertTrue(far.gainHF < 0.06f, "Expected deep muffled far explosion, got ${far.gainHF}")
    }

    @Test
    fun `ender pearls keep map-wide floor volume while applying distance LPF`() {
        val params = AcousticParams(loudRange = 200f, distantPearlFloor = 0.15f, mufflingStrength = 0.8f)
        val pearl = SoundRangeEngine.classify("mob.endermen.portal")

        val own = SoundRangeEngine.computeAcoustics(pearl, 0.5, 0.5, 1.0f, params)
        assertFalse(own.managed)

        val near = SoundRangeEngine.computeAcoustics(pearl, 8.0, 8.0, 1.0f, params)
        assertTrue(near.audible)
        assertEquals(1.0f, near.gain, 0.001f)
        assertEquals(1.0f, near.gainHF, 0.001f)

        val crossMap = SoundRangeEngine.computeAcoustics(pearl, 250.0, 250.0, 1.0f, params)
        assertTrue(crossMap.audible)
        assertEquals(0.15f, crossMap.gain, 0.005f)
        assertTrue(crossMap.gainHF < 0.05f, "Expected deeply muffled cross-map pearl, got ${crossMap.gainHF}")
    }

    @Test
    fun `remote player tracker triggers walk steps, sprint-jump landings, and skips sneaking or teleports`() {
        val state = RemotePlayerMotionState(0.0, 64.0, 0.0)

        var walkTriggers = 0
        var t = 1000L
        for (tick in 1..20) {
            t += 50L
            val trigger = RemoteFootstepTracker.updateMotionState(
                state = state,
                x = tick * 0.25,
                y = 64.0,
                z = 0.0,
                onGround = true,
                sneaking = false,
                nowMs = t,
                currentTick = tick.toLong(),
            )
            if (trigger == StepTrigger.WALK) walkTriggers++
        }
        assertTrue(walkTriggers >= 2, "Expected rhythmic walk footsteps over 5 blocks, got $walkTriggers")

        val sneakState = RemotePlayerMotionState(0.0, 64.0, 0.0)
        for (tick in 1..20) {
            val trigger = RemoteFootstepTracker.updateMotionState(
                state = sneakState,
                x = tick * 0.2,
                y = 64.0,
                z = 0.0,
                onGround = true,
                sneaking = true,
                nowMs = 5000L + tick * 50L,
                currentTick = tick.toLong(),
            )
            assertEquals(StepTrigger.NONE, trigger)
        }

        val jumpState = RemotePlayerMotionState(0.0, 64.0, 0.0)
        RemoteFootstepTracker.updateMotionState(jumpState, 0.5, 64.5, 0.0, false, false, 1000L, 1)
        RemoteFootstepTracker.updateMotionState(jumpState, 1.0, 65.1, 0.0, false, false, 1050L, 2)
        RemoteFootstepTracker.updateMotionState(jumpState, 1.5, 64.6, 0.0, false, false, 1100L, 3)
        val landing = RemoteFootstepTracker.updateMotionState(jumpState, 2.0, 64.0, 0.0, true, false, 1150L, 4)
        assertEquals(StepTrigger.LAND, landing)

        val tpTrigger = RemoteFootstepTracker.updateMotionState(jumpState, 50.0, 64.0, 0.0, true, false, 2000L, 5)
        assertEquals(StepTrigger.NONE, tpTrigger)
    }

    @Test
    fun `remote action and explosion deduplication prevent double audio`() {
        RemoteFootstepTracker.recordServerFootstep(10.0, 64.0, 20.0, 1000L)
        assertTrue(RemoteFootstepTracker.hasRecentServerFootstepNear(11.0, 64.0, 21.0, 1200L))
        assertFalse(RemoteFootstepTracker.hasRecentServerFootstepNear(11.0, 64.0, 21.0, 2000L))

        // Block update within 15m should not synthesize
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 20.0, 64.0, 0.0, 12.0, 38.0, 1000L))
        // Block update at 24m synthesizes once, then cools down briefly
        assertTrue(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 24.0, 64.0, 0.0, 24.0, 38.0, 1000L))
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 24.5, 64.0, 0.0, 24.5, 38.0, 1040L))
        // Server dig.* sound suppresses nearby synthesis
        RemoteActionTracker.recordServerSound("dig.cloth", 30.0, 64.0, 0.0, 2000L)
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 30.5, 64.0, 0.0, 30.5, 38.0, 2100L))

        // Server hurt sound suppresses distant hurt synthesis
        RemoteActionTracker.recordServerSound("game.player.hurt", 25.0, 64.0, 0.0, 3000L)
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.HURT, 25.5, 64.0, 0.0, 25.5, 38.0, 3100L))
        assertTrue(RemoteActionTracker.shouldSynthesize(RemoteActionKind.HURT, 25.5, 64.0, 0.0, 25.5, 38.0, 3600L))

        // Explosion dedup
        assertFalse(DistantExplosionTracker.shouldSynthesize(100.0, 64.0, 0.0, 40.0, 200.0, 1000L))
        assertTrue(DistantExplosionTracker.shouldSynthesize(110.0, 64.0, 0.0, 110.0, 200.0, 1000L))
        assertFalse(DistantExplosionTracker.shouldSynthesize(113.0, 65.0, 2.0, 113.0, 200.0, 1100L))
        assertTrue(DistantExplosionTracker.shouldSynthesize(110.0, 64.0, 0.0, 110.0, 200.0, 1600L))
    }
}
