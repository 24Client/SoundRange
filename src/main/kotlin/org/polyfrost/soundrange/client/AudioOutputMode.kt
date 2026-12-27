package org.polyfrost.soundrange.client

enum class AudioOutputMode(
    val displayName: String,
    val usesHrtf: Boolean,
    val usesRaceXtc: Boolean,
) {
    HEADPHONES("Headphones", usesHrtf = true, usesRaceXtc = false),
    SPEAKERS("Speakers", usesHrtf = false, usesRaceXtc = false),
    BINAURAL_SPEAKERS("Binaural Speakers", usesHrtf = true, usesRaceXtc = true),
    ;

    fun next(): AudioOutputMode {
        val values = entries
        return values[(ordinal + 1) % values.size]
    }

    companion object {
        @JvmStatic
        fun fromIndex(index: Int): AudioOutputMode {
            val values = entries
            if (index !in values.indices) return HEADPHONES
            return values[index]
        }
    }
}
