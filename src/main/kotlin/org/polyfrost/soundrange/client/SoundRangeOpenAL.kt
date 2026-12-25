package org.polyfrost.soundrange.client

import org.apache.logging.log4j.LogManager
import org.lwjgl.openal.AL
import org.lwjgl.openal.AL10
import org.lwjgl.openal.AL11
import org.lwjgl.openal.EXTEfx

object SoundRangeOpenAL {
    private val LOGGER = LogManager.getLogger("SoundRange/OpenAL")

    @Volatile
    private var efxChecked = false

    @Volatile
    private var efxFilterSupported = false

    @Volatile
    private var efxReverbSupported = false

    @Volatile
    private var efxLoggedFilter = false

    @Volatile
    private var efxLoggedReverb = false

    @Volatile
    private var reverbEffectId = 0

    @Volatile
    private var reverbSlotId = 0

    @JvmStatic
    fun resetCapabilities() {
        efxChecked = false
        efxFilterSupported = false
        efxReverbSupported = false
        efxLoggedFilter = false
        efxLoggedReverb = false
        reverbEffectId = 0
        reverbSlotId = 0
    }

    private fun ensureCapabilities() {
        if (efxChecked) return
        try {
            val caps = AL.getCapabilities()
            efxFilterSupported =
                caps.alGenFilters != 0L &&
                caps.alDeleteFilters != 0L &&
                caps.alFilteri != 0L &&
                caps.alFilterf != 0L
            efxReverbSupported =
                efxFilterSupported &&
                caps.alGenEffects != 0L &&
                caps.alDeleteEffects != 0L &&
                caps.alEffecti != 0L &&
                caps.alEffectf != 0L &&
                caps.alGenAuxiliaryEffectSlots != 0L &&
                caps.alDeleteAuxiliaryEffectSlots != 0L &&
                caps.alAuxiliaryEffectSloti != 0L &&
                caps.alSource3i != 0L
        } catch (t: Throwable) {
            LOGGER.warn("OpenAL EFX capability check failed; distance muffling & reverb bypassed", t)
            efxFilterSupported = false
            efxReverbSupported = false
        }
        efxChecked = true
    }

    private fun ensureReverbBus(): Int {
        if (!efxReverbSupported) return 0
        if (reverbSlotId != 0) return reverbSlotId

        try {
            AL10.alGetError()
            val effect = EXTEfx.alGenEffects()
            val slot = EXTEfx.alGenAuxiliaryEffectSlots()
            if (AL10.alGetError() != AL10.AL_NO_ERROR || effect == 0 || slot == 0) {
                efxReverbSupported = false
                return 0
            }

            // Warm open-air / floating-island outdoor reverb:
            // longer pre-delay (~55ms) avoids indoor bathroom coloration and gives subconscious open-space depth.
            EXTEfx.alEffecti(effect, EXTEfx.AL_EFFECT_TYPE, EXTEfx.AL_EFFECT_REVERB)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_DENSITY, 0.70f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_DIFFUSION, 0.85f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_GAIN, 0.42f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_GAINHF, 0.45f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_DECAY_TIME, 1.95f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_DECAY_HFRATIO, 0.25f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_REFLECTIONS_GAIN, 0.18f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_REFLECTIONS_DELAY, 0.025f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_LATE_REVERB_GAIN, 0.88f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_LATE_REVERB_DELAY, 0.055f)
            EXTEfx.alEffectf(effect, EXTEfx.AL_REVERB_AIR_ABSORPTION_GAINHF, 0.96f)

            EXTEfx.alAuxiliaryEffectSloti(slot, EXTEfx.AL_EFFECTSLOT_EFFECT, effect)
            val err = AL10.alGetError()
            if (err != AL10.AL_NO_ERROR) {
                LOGGER.warn("OpenAL EFX outdoor reverb init failed (error=0x{})", Integer.toHexString(err))
                EXTEfx.alDeleteAuxiliaryEffectSlots(slot)
                EXTEfx.alDeleteEffects(effect)
                efxReverbSupported = false
                return 0
            }

            reverbEffectId = effect
            reverbSlotId = slot
            if (!efxLoggedReverb) {
                efxLoggedReverb = true
                LOGGER.info("OpenAL EFX distant outdoor reverb active")
            }
            return reverbSlotId
        } catch (t: Throwable) {
            LOGGER.warn("Failed to initialize OpenAL EFX outdoor reverb bus", t)
            efxReverbSupported = false
            return 0
        }
    }

    @JvmStatic
    fun applyToChannel(channelObj: Any?, gain: Float, gainHF: Float, reverbSend: Float) {
        val channel = channelObj as? SoundRangeChannel ?: return
        val source = channel.`soundrange$getSource`()
        if (source == 0) return

        try {
            // Keep 3D spatialization & HRTF active while replacing OpenAL's linear rolloff with our custom curve.
            AL10.alSourcei(source, AL10.AL_DISTANCE_MODEL, AL11.AL_LINEAR_DISTANCE_CLAMPED)
            AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0.0f)
            AL10.alSourcef(source, AL10.AL_GAIN, gain.coerceIn(0.0f, 1.0f))

            ensureCapabilities()
            if (!efxFilterSupported) return

            // 1. Direct path Low-Pass Filter (air absorption & floor/wall occlusion)
            val clampedHF = gainHF.coerceIn(0.02f, 1.0f)
            if (clampedHF < 0.995f) {
                var filterId = channel.`soundrange$getFilterId`()
                if (filterId == 0) {
                    AL10.alGetError()
                    val created = EXTEfx.alGenFilters()
                    val err = AL10.alGetError()
                    if (err == AL10.AL_NO_ERROR && created != 0) {
                        filterId = created
                        channel.`soundrange$setFilterId`(filterId)
                    } else {
                        return
                    }
                }
                AL10.alGetError()
                EXTEfx.alFilteri(filterId, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS)
                EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAIN, 1.0f)
                EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAINHF, clampedHF)
                AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, filterId)
                val bindErr = AL10.alGetError()
                if (!efxLoggedFilter) {
                    efxLoggedFilter = true
                    if (bindErr == AL10.AL_NO_ERROR) {
                        LOGGER.info("OpenAL EFX low-pass filter active")
                    } else {
                        LOGGER.warn("OpenAL EFX filter bind error=0x{}", Integer.toHexString(bindErr))
                    }
                }
            } else if (channel.`soundrange$getFilterId`() != 0) {
                AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL)
            }

            // 2. Auxiliary outdoor reverb send (Direct-to-Reverberant Ratio depth cue)
            val clampedSend = reverbSend.coerceIn(0.0f, 0.90f)
            if (clampedSend > 0.005f && gain > 0.0005f && efxReverbSupported) {
                val slot = ensureReverbBus()
                if (slot != 0) {
                    var sendFilter = channel.`soundrange$getSendFilterId`()
                    if (sendFilter == 0) {
                        AL10.alGetError()
                        val created = EXTEfx.alGenFilters()
                        if (AL10.alGetError() == AL10.AL_NO_ERROR && created != 0) {
                            sendFilter = created
                            channel.`soundrange$setSendFilterId`(sendFilter)
                        }
                    }
                    if (sendFilter != 0) {
                        EXTEfx.alFilteri(sendFilter, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS)
                        EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAIN, clampedSend)
                        EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAINHF, (clampedHF * 0.85f).coerceIn(0.05f, 0.70f))
                        AL11.alSource3i(source, EXTEfx.AL_AUXILIARY_SEND_FILTER, slot, 0, sendFilter)
                    }
                }
            } else if (channel.`soundrange$getSendFilterId`() != 0 && efxReverbSupported) {
                AL11.alSource3i(source, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 0, EXTEfx.AL_FILTER_NULL)
            }
        } catch (t: Throwable) {
            if (!efxLoggedFilter) {
                efxLoggedFilter = true
                LOGGER.warn("Failed to apply OpenAL acoustic parameters to source {}", source, t)
            }
        }
    }

    @JvmStatic
    fun cleanupChannelFilter(channel: SoundRangeChannel) {
        val filterId = channel.`soundrange$getFilterId`()
        val sendFilterId = channel.`soundrange$getSendFilterId`()
        if (filterId == 0 && sendFilterId == 0) return

        channel.`soundrange$setFilterId`(0)
        channel.`soundrange$setSendFilterId`(0)

        try {
            val source = channel.`soundrange$getSource`()
            if (efxFilterSupported) {
                if (source != 0 && filterId != 0) {
                    AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL)
                }
                if (source != 0 && sendFilterId != 0 && efxReverbSupported) {
                    AL11.alSource3i(source, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 0, EXTEfx.AL_FILTER_NULL)
                }
                if (filterId != 0) {
                    EXTEfx.alDeleteFilters(filterId)
                }
                if (sendFilterId != 0) {
                    EXTEfx.alDeleteFilters(sendFilterId)
                }
            }
        } catch (t: Throwable) {
            LOGGER.debug("Failed to clean up OpenAL EFX filters ({}, {})", filterId, sendFilterId, t)
        }
    }
}
