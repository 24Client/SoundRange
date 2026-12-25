package org.polyfrost.soundrange.client

object SoundRangeClient {
    fun initialize() {
        SoundRangeConfig.preload()
        if (SoundRangeConfig.enabled && SoundRangeConfig.binauralAudio) {
            SoundFixCompat.scheduleInitialBinauralSync()
        }
    }
}
