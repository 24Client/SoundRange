package org.polyfrost.soundrange.client

enum class AudioOutputMode(
    val displayName: String,
    val usesHrtf: Boolean,
) {
    HEADPHONES("Headphones", true),
    SPEAKERS("Speakers", false),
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
