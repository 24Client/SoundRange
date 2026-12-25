package org.polyfrost.soundrange

import net.fabricmc.api.ClientModInitializer
import org.polyfrost.soundrange.client.SoundRangeClient

class SoundRangeEntrypoint : ClientModInitializer {
    override fun onInitializeClient() {
        SoundRangeClient.initialize()
    }
}
