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
    private var efxSupported = false

    @Volatile
    private var efxLoggedStatus = false

    @JvmStatic
    fun resetCapabilities() {
        efxChecked = false
        efxSupported = false
        efxLoggedStatus = false
    }

    private fun isEfxAvailable(): Boolean {
        if (!efxChecked) {
            efxSupported = try {
                val caps = AL.getCapabilities()
                caps.alGenFilters != 0L &&
                    caps.alDeleteFilters != 0L &&
                    caps.alFilteri != 0L &&
                    caps.alFilterf != 0L
            } catch (t: Throwable) {
                LOGGER.warn("OpenAL EFX capability check failed; distance muffling will be bypassed", t)
                false
            }
            efxChecked = true
            if (!efxSupported) {
                LOGGER.warn("OpenAL EFX extension unavailable on current audio device; distance muffling disabled")
            }
        }
        return efxSupported
    }

    @JvmStatic
    fun applyToChannel(channelObj: Any?, gain: Float, gainHF: Float) {
        val channel = channelObj as? SoundRangeChannel ?: return
        val source = channel.`soundrange$getSource`()
        if (source == 0) return

        try {
            // Keep 3D spatialization & HRTF active while replacing OpenAL's linear rolloff with our custom curve.
            AL10.alSourcei(source, AL10.AL_DISTANCE_MODEL, AL11.AL_LINEAR_DISTANCE_CLAMPED)
            AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0.0f)
            AL10.alSourcef(source, AL10.AL_GAIN, gain.coerceIn(0.0f, 1.0f))

            if (!isEfxAvailable()) return

            val clampedHF = gainHF.coerceIn(0.003f, 1.0f)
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
                        if (!efxLoggedStatus) {
                            efxLoggedStatus = true
                            LOGGER.warn("OpenAL EFX alGenFilters failed (error=0x{})", Integer.toHexString(err))
                        }
                        return
                    }
                }
                AL10.alGetError()
                EXTEfx.alFilteri(filterId, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS)
                EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAIN, 1.0f)
                EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAINHF, clampedHF)
                AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, filterId)
                val bindErr = AL10.alGetError()
                if (!efxLoggedStatus) {
                    efxLoggedStatus = true
                    if (bindErr == AL10.AL_NO_ERROR) {
                        LOGGER.info("OpenAL EFX low-pass filter active")
                    } else {
                        LOGGER.warn("OpenAL EFX filter bind error=0x{}", Integer.toHexString(bindErr))
                    }
                }
            } else if (channel.`soundrange$getFilterId`() != 0) {
                AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL)
            }
        } catch (t: Throwable) {
            if (!efxLoggedStatus) {
                efxLoggedStatus = true
                LOGGER.warn("Failed to apply OpenAL acoustic parameters to source {}", source, t)
            }
        }
    }

    @JvmStatic
    fun cleanupChannelFilter(channel: SoundRangeChannel) {
        val filterId = channel.`soundrange$getFilterId`()
        if (filterId == 0) return
        channel.`soundrange$setFilterId`(0)

        try {
            val source = channel.`soundrange$getSource`()
            if (isEfxAvailable()) {
                if (source != 0) {
                    AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL)
                }
                EXTEfx.alDeleteFilters(filterId)
            }
        } catch (t: Throwable) {
            LOGGER.debug("Failed to clean up OpenAL EFX filter {}", filterId, t)
        }
    }
}
