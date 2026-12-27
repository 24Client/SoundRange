package org.polyfrost.soundrange.test

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.polyfrost.soundrange.client.AcousticParams
import org.polyfrost.soundrange.client.AudioOutputMode
import org.polyfrost.soundrange.client.BinauralTestSound
import org.polyfrost.soundrange.client.DistantExplosionTracker
import org.polyfrost.soundrange.client.ProjectileAcousticParams
import org.polyfrost.soundrange.client.ProjectileAcoustics
import org.polyfrost.soundrange.client.ProjectileKind
import org.polyfrost.soundrange.client.ProjectileSynth
import org.polyfrost.soundrange.client.RaceCrosstalkFilter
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

        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("gui.button.press").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("note.pling").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.pop").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.orb").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("random.successful_hit").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("mob.villager.idle").tier)
        assertEquals(SoundTier.EXEMPT, SoundRangeEngine.classify("music.game").tier)
    }

    @Test
    fun `4m is full crisp volume while 16m and 30m stay clearly audible with progressive depth cues`() {
        val params = AcousticParams(mufflingStrength = 0.75f, reverbStrength = 0.75f, footstepRange = 44f, footstepBoost = 1.6f)
        val profile = SoundRangeEngine.classify("step.cloth")

        val selfStep = SoundRangeEngine.computeAcoustics(profile, 1.62, 0.2, 0.15f, params)
        assertFalse(selfStep.managed)
        assertEquals(1.0f, selfStep.gainHF)
        assertEquals(0.0f, selfStep.reverbSend)

        val four = SoundRangeEngine.computeAcoustics(profile, 4.0, 4.0, 0.15f, params)
        val sixteen = SoundRangeEngine.computeAcoustics(profile, 16.0, 16.0, 0.15f, params)
        val thirty = SoundRangeEngine.computeAcoustics(profile, 30.0, 30.0, 0.15f, params)
        val beyond = SoundRangeEngine.computeAcoustics(profile, 55.0, 55.0, 0.15f, params)

        // 4 blocks clear LOS: 100% crisp, 100% dry, full base volume
        assertEquals(1.0f, four.gainHF, 0.001f)
        assertEquals(0.0f, four.reverbSend, 0.001f)
        assertEquals(0.24f, four.gain, 0.005f)

        // Strictly monotonic volume, brightness, and increasing reverb depth cue
        assertTrue(four.gain > sixteen.gain && sixteen.gain > thirty.gain)
        assertTrue(four.gainHF > sixteen.gainHF && sixteen.gainHF > thirty.gainHF)
        assertTrue(four.reverbSend < sixteen.reverbSend && sixteen.reverbSend < thirty.reverbSend)

        // 16m and 30m must remain clearly audible (not crushed into silence)
        assertTrue(sixteen.gain >= 0.10f, "Expected clearly audible 16m footsteps, got ${sixteen.gain}")
        assertTrue(thirty.gain >= 0.06f, "Expected clearly audible 30m footsteps, got ${thirty.gain}")
        assertTrue(sixteen.gainHF in 0.25f..0.60f, "Expected warm mid-distance LPF at 16m, got ${sixteen.gainHF}")
        assertTrue(thirty.gainHF < 0.30f, "Expected deeper LPF at 30m, got ${thirty.gainHF}")
        assertFalse(beyond.audible)
    }

    @Test
    fun `close player above a floor or behind a wall stays clearly audible yet warmly muffled`() {
        val params = AcousticParams(mufflingStrength = 0.75f, blockOcclusion = true, footstepRange = 44f, footstepBoost = 1.6f)
        val profile = SoundRangeEngine.classify("step.cloth")

        val clearClose = SoundRangeEngine.computeAcoustics(profile, 7.2, 4.0, 0.15f, params, occlusionBlocks = 0.0)
        val aboveFloor = SoundRangeEngine.computeAcoustics(profile, 7.2, 4.0, 0.15f, params, occlusionBlocks = 2.0)

        assertTrue(aboveFloor.audible)
        // Must stay loud enough to hear clearly when only 4m forward / 6m up
        assertTrue(aboveFloor.gain >= clearClose.gain * 0.65f, "Close occluded player should remain loud, got ${aboveFloor.gain} vs ${clearClose.gain}")
        // And have a warm floor/wall filter hint rather than underwater silence
        assertTrue(aboveFloor.gainHF in 0.15f..0.45f, "Expected warm floor muffle, got ${aboveFloor.gainHF}")
    }

    @Test
    fun `explosions carry across map with progressive LPF and open-air reverb tail`() {
        val params = AcousticParams(loudRange = 220f, mufflingStrength = 0.75f, reverbStrength = 0.75f)
        val profile = SoundRangeEngine.classify("random.explode")

        val close = SoundRangeEngine.computeAcoustics(profile, 8.0, 8.0, 1.0f, params)
        val mid = SoundRangeEngine.computeAcoustics(profile, 80.0, 80.0, 1.0f, params)
        val far = SoundRangeEngine.computeAcoustics(profile, 160.0, 160.0, 1.0f, params)

        assertTrue(close.audible && mid.audible && far.audible)
        assertEquals(1.0f, close.gain, 0.001f)
        assertEquals(1.0f, close.gainHF, 0.001f)
        assertEquals(0.0f, close.reverbSend, 0.001f)

        assertTrue(close.gain > mid.gain && mid.gain > far.gain)
        assertTrue(close.gainHF > mid.gainHF && mid.gainHF > far.gainHF)
        assertTrue(mid.reverbSend > 0.15f && far.reverbSend > mid.reverbSend, "Expected growing outdoor reverb tail")
        assertTrue(far.gain >= 0.08f, "Expected clearly audible distant cross-map explosion, got ${far.gain}")
    }

    @Test
    fun `ender pearls keep map-wide floor volume with distance LPF and reverb`() {
        val params = AcousticParams(loudRange = 220f, distantPearlFloor = 0.15f, mufflingStrength = 0.75f, reverbStrength = 0.75f)
        val pearl = SoundRangeEngine.classify("mob.endermen.portal")

        val own = SoundRangeEngine.computeAcoustics(pearl, 0.5, 0.5, 1.0f, params)
        assertFalse(own.managed)

        val near = SoundRangeEngine.computeAcoustics(pearl, 8.0, 8.0, 1.0f, params)
        assertTrue(near.audible)
        assertEquals(1.0f, near.gain, 0.001f)
        assertEquals(1.0f, near.gainHF, 0.001f)

        val crossMap = SoundRangeEngine.computeAcoustics(pearl, 250.0, 250.0, 1.0f, params)
        assertTrue(crossMap.audible)
        assertTrue(crossMap.gain >= 0.15f)
        assertTrue(crossMap.gainHF < 0.15f, "Expected muffled cross-map pearl, got ${crossMap.gainHF}")
        assertTrue(crossMap.reverbSend > 0.45f, "Expected spacious reverb on cross-map pearl, got ${crossMap.reverbSend}")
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

        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 20.0, 64.0, 0.0, 12.0, 44.0, 1000L))
        assertTrue(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 24.0, 64.0, 0.0, 24.0, 44.0, 1000L))
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 24.5, 64.0, 0.0, 24.5, 44.0, 1040L))
        RemoteActionTracker.recordServerSound("dig.cloth", 30.0, 64.0, 0.0, 2000L)
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.BLOCK, 30.5, 64.0, 0.0, 30.5, 44.0, 2100L))

        RemoteActionTracker.recordServerSound("game.player.hurt", 25.0, 64.0, 0.0, 3000L)
        assertFalse(RemoteActionTracker.shouldSynthesize(RemoteActionKind.HURT, 25.5, 64.0, 0.0, 25.5, 44.0, 3100L))
        assertTrue(RemoteActionTracker.shouldSynthesize(RemoteActionKind.HURT, 25.5, 64.0, 0.0, 25.5, 44.0, 3600L))

        assertFalse(DistantExplosionTracker.shouldSynthesize(100.0, 64.0, 0.0, 40.0, 220.0, 1000L))
        assertTrue(DistantExplosionTracker.shouldSynthesize(110.0, 64.0, 0.0, 110.0, 220.0, 1000L))
        assertFalse(DistantExplosionTracker.shouldSynthesize(113.0, 65.0, 2.0, 113.0, 220.0, 1100L))
        assertTrue(DistantExplosionTracker.shouldSynthesize(110.0, 64.0, 0.0, 110.0, 220.0, 1600L))

        // Fireball throw synthesis works at close range (0-15b) and long range when server omits it
        assertTrue(RemoteActionTracker.shouldSynthesizeFireballLaunch(2.0, 65.0, 2.0, 2.0, 72.0, 5000L))
        assertTrue(RemoteActionTracker.shouldSynthesizeFireballLaunch(40.0, 65.0, 0.0, 40.0, 72.0, 5000L))
        // Suppresses synthesis if the server already sent mob.ghast.fireball nearby
        RemoteActionTracker.recordServerSound("mob.ghast.fireball", 10.0, 65.0, 0.0, 6000L)
        assertFalse(RemoteActionTracker.shouldSynthesizeFireballLaunch(11.0, 65.0, 0.5, 11.0, 72.0, 6050L))
    }

    @Test
    fun `projectile synthesizer generates valid non-silent seamless PCM loops for all projectile types`() {
        for (kind in ProjectileKind.entries) {
            val pcm = ProjectileSynth.synthesizePcm16(kind)
            assertEquals(ProjectileSynth.LOOP_SAMPLES, pcm.size)
            val maxAbs = pcm.maxOf { abs(it.toInt()) }
            assertTrue(maxAbs > 10000, "Expected healthy waveform amplitude for $kind, got $maxAbs")
        }
    }

    @Test
    fun `physics Doppler raises pitch on approach, neutral at closest pass, and lowers on recede`() {
        // Arrow flying along -Z at 60 m/s passing 2m to the right of listener at origin
        val approaching = ProjectileAcoustics.computeDopplerFactor(
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 20.0, 0.0, 0.0, -60.0,
        )
        val passing = ProjectileAcoustics.computeDopplerFactor(
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 0.0, 0.0, 0.0, -60.0,
        )
        val receding = ProjectileAcoustics.computeDopplerFactor(
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, -20.0, 0.0, 0.0, -60.0,
        )

        assertTrue(approaching > 1.18 && approaching < 1.24, "Expected ~1.21x approach shift, got $approaching")
        assertEquals(1.0, passing, 0.001)
        assertTrue(receding > 0.83 && receding < 0.88, "Expected ~0.85x recede shift, got $receding")

        // Falling TNT only plays while actually descending
        val params = ProjectileAcousticParams(maxRange = 48f)
        val stationaryTnt = ProjectileAcoustics.evaluate(
            ProjectileKind.FALLING_TNT, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 12.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0f, params,
        )
        val fallingTnt = ProjectileAcoustics.evaluate(
            ProjectileKind.FALLING_TNT, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 12.0, 0.0, 0.0, -20.0, 0.0, 0.0, 1.0f, params,
        )
        assertFalse(stationaryTnt.audible)
        assertTrue(fallingTnt.audible)
        assertTrue(fallingTnt.pitch > 1.0f, "Approaching falling TNT should shift slightly higher in pitch")

        // Arrow at 28 blocks remains clearly audible at the new default 40% volume
        val midArrow = ProjectileAcoustics.evaluate(
            ProjectileKind.ARROW, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 28.0, 0.0, 0.0, -52.0, 0.0, 1.0f, params,
        )
        assertTrue(midArrow.audible && midArrow.gain >= 0.045f, "Expected audible arrow at 28m, got ${midArrow.gain}")

        // NaN position/velocity is safely rejected
        val nanFireball = ProjectileAcoustics.evaluate(
            ProjectileKind.FIREBALL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            Double.NaN, 0.0, 10.0, Double.NaN, 0.0, -20.0, 0.0, 1.0f, params,
        )
        assertFalse(nanFireball.audible)

        // Seamless overlay resampler produces valid LOOP_SAMPLES mono buffer & live overlay volume scales 0%-1000%
        val samplePcm = ProjectileSynth.toDirectByteBuffer(ProjectileSynth.synthesizeBasePcm16(ProjectileKind.ENDER_PEARL))
        val overlay = ProjectileSynth.prepareSeamlessOverlay(samplePcm, 44100f, 1, false)
        assertTrue(overlay != null && overlay.size == ProjectileSynth.LOOP_SAMPLES)
        val pearlOverlay = ProjectileSynth.synthesizeOverlayPcm16(ProjectileKind.ENDER_PEARL, overlay)
        assertTrue(pearlOverlay != null && pearlOverlay.size == ProjectileSynth.LOOP_SAMPLES)

        val pearl0 = ProjectileAcoustics.evaluate(
            ProjectileKind.ENDER_PEARL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 24.0, 0.0, 0.0, -28.0, 0.0, 1.0f,
            params.copy(overlayVolumeScale = 0.0f),
        )
        val pearl100 = ProjectileAcoustics.evaluate(
            ProjectileKind.ENDER_PEARL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 24.0, 0.0, 0.0, -28.0, 0.0, 1.0f,
            params.copy(overlayVolumeScale = 1.0f),
        )
        val pearl800 = ProjectileAcoustics.evaluate(
            ProjectileKind.ENDER_PEARL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            2.0, 0.0, 24.0, 0.0, 0.0, -28.0, 0.0, 1.0f,
            params.copy(overlayVolumeScale = 8.0f),
        )
        assertEquals(0.0f, pearl0.overlayGain, 0.001f)
        assertTrue(pearl100.overlayGain > pearl100.gain, "Overlay at 100% should stand out above air layer")
        assertTrue(pearl800.overlayGain > pearl100.overlayGain, "Overlay should scale cleanly up to 1000%")
        assertTrue(pearl100.overlayGainHF > pearl100.gainHF, "Overlay keeps gentler LPF so it stays identifiable at distance")
    }

    @Test
    fun `audio output mode cycles cleanly across headphones, speakers, and binaural speakers`() {
        assertEquals(AudioOutputMode.HEADPHONES, AudioOutputMode.fromIndex(0))
        assertEquals(AudioOutputMode.SPEAKERS, AudioOutputMode.fromIndex(1))
        assertEquals(AudioOutputMode.BINAURAL_SPEAKERS, AudioOutputMode.fromIndex(2))
        assertEquals(AudioOutputMode.HEADPHONES, AudioOutputMode.fromIndex(-1))
        assertEquals(AudioOutputMode.HEADPHONES, AudioOutputMode.fromIndex(99))

        assertTrue(AudioOutputMode.HEADPHONES.usesHrtf)
        assertFalse(AudioOutputMode.HEADPHONES.usesRaceXtc)
        assertFalse(AudioOutputMode.SPEAKERS.usesHrtf)
        assertFalse(AudioOutputMode.SPEAKERS.usesRaceXtc)
        assertTrue(AudioOutputMode.BINAURAL_SPEAKERS.usesHrtf)
        assertTrue(AudioOutputMode.BINAURAL_SPEAKERS.usesRaceXtc)

        assertEquals("Headphones", AudioOutputMode.HEADPHONES.displayName)
        assertEquals("Speakers", AudioOutputMode.SPEAKERS.displayName)
        assertEquals("Binaural Speakers", AudioOutputMode.BINAURAL_SPEAKERS.displayName)

        assertEquals(AudioOutputMode.SPEAKERS, AudioOutputMode.HEADPHONES.next())
        assertEquals(AudioOutputMode.BINAURAL_SPEAKERS, AudioOutputMode.SPEAKERS.next())
        assertEquals(AudioOutputMode.HEADPHONES, AudioOutputMode.BINAURAL_SPEAKERS.next())
    }

    @Test
    fun `RACE crosstalk filter applies delayed recursive band-limited cancellation and stays bounded`() {
        val sr = 48000
        val filter = RaceCrosstalkFilter(sr)
        filter.setParameters(delayMicros = 125.0, strength = 0.65, immediate = true) // 6.0 samples at 48 kHz

        // 1. Impulse on Left channel only -> inverted delayed cancellation on Right around effective delay,
        //    followed by positive recursive echo on Left around 2d.
        val frames = 64
        val buf = FloatArray(frames * 2)
        buf[0] = 0.8f
        filter.processStereoInterleaved(buf, frames)

        assertTrue(buf[0] > 0.5f, "Direct Left impulse should pass immediately")
        assertEquals(0.0f, buf[1], 0.0001f, "Right channel at n=0 should remain zero before delay d")
        val rightMin = (4..7).minOf { buf[it * 2 + 1] }
        assertTrue(rightMin < -0.10f, "Expected inverted cross-feed on Right around delay d, got $rightMin")
        val leftAt2Delay = (8..15).maxOf { buf[it * 2] }
        assertTrue(leftAt2Delay > 0.03f, "Expected positive recursive cancellation echo on Left around 2d, got $leftAt2Delay")

        // 2. Band-limiting verification: cancellation strength at 1 kHz must exceed 60 Hz sub-bass and 14 kHz highs
        fun measureCrossFeedRatio(freqHz: Double): Double {
            val f = RaceCrosstalkFilter(sr)
            f.setParameters(delayMicros = 100.0, strength = 0.65, immediate = true)
            val n = 4096
            val stereo = FloatArray(n * 2)
            for (i in 0 until n) {
                stereo[i * 2] = (0.5 * sin(2.0 * PI * freqHz * i / sr)).toFloat()
                stereo[i * 2 + 1] = 0.0f
            }
            f.processStereoInterleaved(stereo, n)
            var sumL = 0.0
            var sumR = 0.0
            for (i in n / 2 until n) {
                val l = stereo[i * 2].toDouble()
                val r = stereo[i * 2 + 1].toDouble()
                sumL += l * l
                sumR += r * r
            }
            return sqrt(sumR / sumL.coerceAtLeast(1e-12))
        }

        val ratio60Hz = measureCrossFeedRatio(60.0)
        val ratio1kHz = measureCrossFeedRatio(1000.0)
        val ratio14kHz = measureCrossFeedRatio(14000.0)
        assertTrue(ratio1kHz > ratio60Hz * 1.6, "1 kHz cancellation ($ratio1kHz) should exceed 60 Hz ($ratio60Hz)")
        assertTrue(ratio1kHz > ratio14kHz * 1.4, "1 kHz cancellation ($ratio1kHz) should exceed 14 kHz ($ratio14kHz)")

        // 3. Stress test at maximum strength (0.85) with live fractional delay sweep (50 -> 400 us)
        val stress = RaceCrosstalkFilter(sr)
        stress.setParameters(50.0, 0.85, immediate = true)
        val block = FloatArray(256 * 2)
        var rng = 0x1234567
        for (b in 0 until 20) {
            val sweepUs = 50.0 + (b / 19.0) * 350.0
            stress.setParameters(sweepUs, 0.85, immediate = false)
            for (i in 0 until 256) {
                rng = rng xor (rng shl 13)
                rng = rng xor (rng ushr 17)
                rng = rng xor (rng shl 5)
                val x = (((rng and 0x7FFFFFFF).toFloat() / 0x3FFFFFFF.toFloat()) - 1.0f) * 0.95f
                block[i * 2] = x
                block[i * 2 + 1] = -x // worst-case out-of-phase excitation
            }
            stress.processStereoInterleaved(block, 256)
            for (sample in block) {
                assertTrue(sample.isFinite(), "RACE output must stay finite during live sweep")
                assertTrue(abs(sample) < 1.0f, "Soft limiter must prevent digital clipping, got $sample")
            }
        }

        // 4. reset() clears all delay/filter states cleanly
        stress.reset()
        block.fill(0.0f)
        stress.processStereoInterleaved(block, 256)
        assertEquals(0.0f, block.maxOf { abs(it) }, 1e-6f)
    }

    @Test
    fun `calibration test sound generates dry broadband pulses with silent gaps`() {
        val pcm = BinauralTestSound.synthesizeCalibrationPulsePcm16()
        assertEquals(BinauralTestSound.LOOP_SAMPLES, pcm.size)
        val maxAbs = pcm.maxOf { abs(it.toInt()) }
        assertTrue(maxAbs > 15000, "Expected crisp broadband pulse amplitude, got $maxAbs")

        // Between 0.22s and 0.35s should be completely silent (dry gap between pulses)
        val gapStart = (BinauralTestSound.SAMPLE_RATE * 0.22).toInt()
        val gapEnd = (BinauralTestSound.SAMPLE_RATE * 0.35).toInt()
        var gapPeak = 0
        for (i in gapStart until gapEnd) {
            val a = abs(pcm[i].toInt())
            if (a > gapPeak) gapPeak = a
        }
        assertTrue(gapPeak < 100, "Expected clean silent gap between dry pulses, got $gapPeak")
    }
}
