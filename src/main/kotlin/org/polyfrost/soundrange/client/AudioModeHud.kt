package org.polyfrost.soundrange.client

import org.polyfrost.oneconfig.api.config.v1.annotations.Text
import org.polyfrost.oneconfig.api.hud.v1.HudManager
import org.polyfrost.oneconfig.api.hud.v1.TextHud

class AudioModeHud : TextHud(
    id = "soundrange_audio_mode.json",
    title = "Audio Mode",
    category = Category.INFO,
    prefix = "",
) {
    @Text(
        title = "Headphones Text",
        category = "Display",
        subcategory = "Text",
    )
    var headphonesText: String = AudioOutputMode.HEADPHONES.displayName

    @Text(
        title = "Speakers Text",
        category = "Display",
        subcategory = "Text",
    )
    var speakersText: String = AudioOutputMode.SPEAKERS.displayName

    @Text(
        title = "Binaural Speakers Text",
        category = "Display",
        subcategory = "Text",
    )
    var binauralSpeakersText: String = AudioOutputMode.BINAURAL_SPEAKERS.displayName

    override fun updateFrequency(): Long = 100_000_000L

    override fun setup() {
        super.setup()
        if (isReal) {
            updateWhenChanged("headphonesText")
            updateWhenChanged("speakersText")
            updateWhenChanged("binauralSpeakersText")
        }
    }

    override fun getText(): String {
        val mode = SoundRangeConfig.currentOutputMode()
        val label = when (mode) {
            AudioOutputMode.HEADPHONES -> headphonesText
            AudioOutputMode.SPEAKERS -> speakersText
            AudioOutputMode.BINAURAL_SPEAKERS -> binauralSpeakersText
        }
        return if (label.isEmpty() && HudManager.isEditing) {
            mode.displayName
        } else {
            label
        }
    }

    override fun shouldShow(): Boolean =
        SoundRangeConfig.enabled && (getText().isNotEmpty() || prefix.isNotEmpty() || suffix.isNotEmpty())

    override fun defaultPosition(): Pair<Float, Float> = 10f to 10f

    companion object {
        @JvmStatic
        fun refreshAll() {
            for (hud in HudManager.getHudsOfType(AudioModeHud::class.java)) {
                hud.updateAndRecalculate()
            }
            HudManager.invalidate()
        }
    }
}
