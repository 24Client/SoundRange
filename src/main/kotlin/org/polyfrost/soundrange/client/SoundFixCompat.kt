package org.polyfrost.soundrange.client

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.apache.logging.log4j.LogManager
import java.lang.reflect.Field
import java.lang.reflect.Method

object SoundFixCompat {
    private val LOGGER = LogManager.getLogger("SoundRange/SoundFix")

    @Volatile
    private var initialSyncPending = false

    private val isLoaded: Boolean by lazy {
        FabricLoader.getInstance().isModLoaded("soundfix")
    }

    private var hrtfField: Field? = null
    private var engineField: Field? = null
    private var reloadMethod: Method? = null
    private var reflectionResolved = false

    private fun ensureReflection(): Boolean {
        if (!isLoaded) return false
        if (!reflectionResolved) {
            reflectionResolved = true
            try {
                val sfClass = Class.forName("io.github.moehreag.soundfix.SoundFix")
                hrtfField = sfClass.getField("hrtfEnabled")
                engineField = sfClass.getField("engine")
                val engineClass = Class.forName("io.github.moehreag.soundfix.sounds.SoundEngine")
                reloadMethod = engineClass.getMethod("reload")
            } catch (t: Throwable) {
                LOGGER.warn("Could not bind SoundFix HRTF fields via reflection", t)
            }
        }
        return hrtfField != null
    }

    @JvmStatic
    fun scheduleInitialBinauralSync() {
        initialSyncPending = true
    }

    /**
     * Called right before SoundFix creates its OpenAL context so HRTF is enabled on the very first init
     * without triggering a redundant audio engine reload.
     */
    @JvmStatic
    fun onSoundEnginePreInit() {
        if (!initialSyncPending) return
        initialSyncPending = false
        if (!SoundRangeConfig.enabled) return
        if (!ensureReflection()) return

        try {
            val field = hrtfField ?: return
            val desired = SoundRangeConfig.currentOutputMode().usesHrtf
            val current = field.getBoolean(null)
            if (current != desired) {
                field.setBoolean(null, desired)
            }
        } catch (t: Throwable) {
            LOGGER.warn("Failed to sync initial SoundFix HRTF state", t)
        }
    }

    @JvmStatic
    fun applyOutputMode(mode: AudioOutputMode, modEnabled: Boolean = SoundRangeConfig.enabled) {
        if (!ensureReflection()) return
        try {
            val field = hrtfField ?: return
            val desiredHrtf = if (modEnabled) mode.usesHrtf else field.getBoolean(null)
            val desiredRace = modEnabled && mode.usesRaceXtc
            val currentHrtf = field.getBoolean(null)
            val currentRace = RaceOutputBridge.isActive()

            if (currentHrtf == desiredHrtf && currentRace == desiredRace) return

            field.setBoolean(null, desiredHrtf)
            val engine = engineField?.get(null)
            if (engine != null) {
                reloadMethod?.invoke(engine)
            }
            val mc = Minecraft.getInstance()
            if (mc != null && mc.options != null) {
                mc.options.save()
            }
        } catch (t: Throwable) {
            LOGGER.warn("Failed to apply SoundFix audio output mode ({})", mode, t)
        }
    }
}
