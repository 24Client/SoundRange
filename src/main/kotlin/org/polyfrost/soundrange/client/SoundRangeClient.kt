package org.polyfrost.soundrange.client

import org.polyfrost.oneconfig.api.hud.v1.HudManager
import org.polyfrost.soundrange.SoundRangeConstants

object SoundRangeClient {
    fun initialize() {
        SoundRangeConfig.preload()
        HudManager.register(AudioModeHud(), SoundRangeConstants.ID)
        if (SoundRangeConfig.enabled) {
            SoundFixCompat.scheduleInitialBinauralSync()
        }
    }
}
