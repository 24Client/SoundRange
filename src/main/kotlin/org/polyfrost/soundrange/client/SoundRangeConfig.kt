package org.polyfrost.soundrange.client

import net.minecraft.client.Minecraft
import org.polyfrost.oneconfig.api.config.v1.Config
import org.polyfrost.oneconfig.api.config.v1.annotations.Button
import org.polyfrost.oneconfig.api.config.v1.annotations.Dropdown
import org.polyfrost.oneconfig.api.config.v1.annotations.Keybind
import org.polyfrost.oneconfig.api.config.v1.annotations.Slider
import org.polyfrost.oneconfig.api.config.v1.annotations.Switch
import org.polyfrost.oneconfig.api.platform.v1.Platform
import org.polyfrost.oneconfig.api.ui.v1.keybind.BindNotInScreen
import org.polyfrost.oneconfig.api.ui.v1.keybind.KeybindHelper
import org.polyfrost.oneconfig.api.ui.v1.keybind.KeybindManager
import org.polyfrost.oneconfig.api.ui.v1.keybind.OneConfigKeybind
import org.polyfrost.soundrange.SoundRangeConstants

object SoundRangeConfig : Config(
    "${SoundRangeConstants.ID}.json",
    SoundRangeConstants.NAME,
    Category.QOL,
) {
    @JvmStatic
    @Switch(
        title = "Enable Sound Range",
        category = "General",
        description = "Extends sound hearing range with distance cues.",
    )
    var enabled = true

    @JvmStatic
    @Dropdown(
        title = "Audio Output Mode",
        category = "General",
        options = ["Headphones", "Speakers", "Binaural Speakers (Experimental)"],
        description = "Selects headphone binaural, stereo speakers, or crosstalk-cancelled binaural speakers.",
    )
    var audioOutputMode = 0

    @Keybind(
        title = "Cycle Output Mode",
        category = "General",
        description = "Cycles between audio output modes.",
    )
    var cycleOutputModeBind = KeybindHelper.builder().build()

    @JvmStatic
    @Volatile
    @Slider(
        title = "Speaker Delay (\u00B5s)",
        category = "General",
        subcategory = "Binaural Speakers",
        description = "Cross-feed delay in microseconds for speaker crosstalk cancellation.",
        min = 50f,
        max = 250f,
        step = 1f,
    )
    var raceDelayMicros = 100f

    @JvmStatic
    @Volatile
    @Slider(
        title = "Cancellation Strength",
        category = "General",
        subcategory = "Binaural Speakers",
        description = "Attenuation gain of the crosstalk cancellation path.",
        min = 0.30f,
        max = 0.85f,
        step = 0.01f,
    )
    var raceStrength = 0.65f

    @Button(
        title = "Calibrate Binaural Speakers",
        category = "General",
        subcategory = "Binaural Speakers",
        description = "Opens an interactive guide to tune delay and strength with a live test sound.",
        text = "Calibrate",
    )
    fun openCalibrationScreen() {
        val current = Minecraft.getInstance()?.screen
        Platform.screen().display(BinauralCalibrationScreen(current))
    }

    private var registeredCycleOutputModeBind: OneConfigKeybind? = null

    private val cycleOutputModeAction: (Boolean) -> Boolean = { pressed ->
        if (pressed && enabled) {
            cycleOutputMode()
        }
        false
    }

    @JvmStatic
    @Switch(
        title = "Distance Muffling",
        category = "General",
        description = "Softens high frequencies on distant sounds.",
    )
    var distanceMuffling = true

    @JvmStatic
    @Slider(
        title = "Muffling Strength",
        category = "General",
        description = "How strongly distant sounds are muffled.",
        min = 0f,
        max = 100f,
        step = 5f,
    )
    var mufflingStrength = 75f

    @JvmStatic
    @Switch(
        title = "Distant Reverb",
        category = "General",
        description = "Adds open-air spatial reverb to distant sounds for depth perception.",
    )
    var distantReverb = true

    @JvmStatic
    @Slider(
        title = "Reverb Strength",
        category = "General",
        description = "How much outdoor reverb is blended into distant sounds.",
        min = 0f,
        max = 100f,
        step = 5f,
    )
    var reverbStrength = 75f

    @JvmStatic
    @Switch(
        title = "Block & Floor Occlusion",
        category = "General",
        description = "Gently muffles sounds passing through solid floors and walls.",
    )
    var blockOcclusion = true

    @JvmStatic
    @Switch(
        title = "Projectile Flight Audio",
        category = "Projectiles",
        description = "Plays 3D looping flight audio for arrows, fireballs, ender pearls, thrown items, and falling TNT.",
    )
    var projectileAudio = true

    @JvmStatic
    @Switch(
        title = "Fireball Throw Sound",
        category = "Projectiles",
        description = "Plays a launch sound when fireballs are thrown if the server omits it.",
    )
    var fireballThrowSound = true

    @JvmStatic
    @Switch(
        title = "Doppler Effect",
        category = "Projectiles",
        description = "Applies realistic pitch shift as projectiles fly toward or past you.",
    )
    var projectileDoppler = true

    @JvmStatic
    @Slider(
        title = "Projectile Hearing Range",
        category = "Projectiles",
        description = "Maximum distance at which flying projectiles become audible, in blocks.",
        min = 16f,
        max = 128f,
        step = 4f,
    )
    var projectileRange = 48f

    @JvmStatic
    @Slider(
        title = "Projectile Volume",
        category = "Projectiles",
        description = "Volume multiplier for flying projectile audio.",
        min = 0f,
        max = 200f,
        step = 5f,
    )
    var projectileVolume = 40f

    @JvmStatic
    @Slider(
        title = "Projectile Overlay Volume",
        category = "Projectiles",
        description = "Volume multiplier for identifying overlays such as fire on fireballs and portal hum on ender pearls.",
        min = 0f,
        max = 1000f,
        step = 25f,
    )
    var projectileOverlayVolume = 100f

    @JvmStatic
    @Slider(
        title = "Footstep Range",
        category = "Ranges",
        description = "Maximum hearing distance for footsteps and movement, in blocks.",
        min = 16f,
        max = 64f,
        step = 2f,
    )
    var footstepRange = 44f

    @JvmStatic
    @Slider(
        title = "Footstep Boost",
        category = "Ranges",
        description = "Boosts other players' footsteps without changing your own.",
        min = 100f,
        max = 300f,
        step = 10f,
    )
    var footstepBoost = 160f

    @JvmStatic
    @Switch(
        title = "Remote Player Footsteps",
        category = "Ranges",
        description = "Plays footsteps for visible players walking beyond normal range.",
    )
    var remotePlayerFootsteps = true

    @JvmStatic
    @Slider(
        title = "Local Action Range",
        category = "Ranges",
        description = "Maximum hearing distance for block placing, breaking, potions, and hits, in blocks.",
        min = 16f,
        max = 64f,
        step = 2f,
    )
    var localActionRange = 44f

    @JvmStatic
    @Switch(
        title = "Remote Blocks & Combat",
        category = "Ranges",
        description = "Plays block, hit, and projectile sounds for visible distant players.",
    )
    var remoteBlocksAndCombat = true

    @JvmStatic
    @Slider(
        title = "Combat & Projectile Range",
        category = "Ranges",
        description = "Maximum hearing distance for bows, fireballs, TNT fuses, and impacts, in blocks.",
        min = 24f,
        max = 128f,
        step = 4f,
    )
    var combatRange = 72f

    @JvmStatic
    @Slider(
        title = "Loud & Explosion Range",
        category = "Ranges",
        description = "Maximum hearing distance for explosions, ender pearls, and thunder, in blocks.",
        min = 64f,
        max = 300f,
        step = 8f,
    )
    var loudRange = 220f

    @JvmStatic
    @Slider(
        title = "Distant Pearl Floor",
        category = "Ranges",
        description = "Minimum volume kept for distant ender pearls across the map.",
        min = 0f,
        max = 40f,
        step = 5f,
    )
    var distantPearlFloor = 15f

    @JvmStatic
    @Switch(
        title = "Distant Explosion Detection",
        category = "Ranges",
        description = "Plays muffled explosion audio for visible distant TNT and explosion effects.",
    )
    var distantExplosionDetection = true

    @JvmStatic
    fun snapshot(): AcousticParams = AcousticParams(
        enabled = enabled,
        distanceMuffling = distanceMuffling,
        mufflingStrength = mufflingStrength / 100f,
        distantReverb = distantReverb,
        reverbStrength = reverbStrength / 100f,
        blockOcclusion = blockOcclusion,
        footstepRange = footstepRange,
        footstepBoost = footstepBoost / 100f,
        combatRange = combatRange,
        localActionRange = localActionRange,
        loudRange = loudRange,
        distantPearlFloor = distantPearlFloor / 100f,
    )

    @JvmStatic
    fun projectileSnapshot(): ProjectileAcousticParams = ProjectileAcousticParams(
        enabled = enabled && projectileAudio,
        dopplerEnabled = projectileDoppler,
        maxRange = projectileRange,
        volumeScale = projectileVolume / 100f,
        overlayVolumeScale = projectileOverlayVolume / 100f,
        distanceMuffling = distanceMuffling,
        mufflingStrength = mufflingStrength / 100f,
        distantReverb = distantReverb,
        reverbStrength = reverbStrength / 100f,
        blockOcclusion = blockOcclusion,
    )

    @JvmStatic
    fun currentOutputMode(): AudioOutputMode = AudioOutputMode.fromIndex(audioOutputMode)

    @JvmStatic
    fun cycleOutputMode(): AudioOutputMode {
        val next = currentOutputMode().next()
        audioOutputMode = next.ordinal
        save()
        if (enabled) {
            SoundFixCompat.applyOutputMode(next, modEnabled = true)
        }
        AudioModeHud.refreshAll()
        return next
    }

    override fun initialize(byConfigManager: Boolean) {
        super.initialize(byConfigManager)
        refreshCycleOutputModeBind()
    }

    private fun refreshCycleOutputModeBind() {
        registeredCycleOutputModeBind?.let { KeybindManager.unregister(it) }
        val src = cycleOutputModeBind
        registeredCycleOutputModeBind = if (!src.isBound) {
            null
        } else {
            BindNotInScreen(src.keyCodes, src.mouseBtns, src.mods, src.durationNanos, cycleOutputModeAction)
                .also { KeybindManager.register(it) }
        }
    }

    init {
        val isBinauralSpeakers: () -> Boolean = { currentOutputMode().usesRaceXtc }
        hideIf("raceDelayMicros") { !isBinauralSpeakers() }
        hideIf("raceStrength") { !isBinauralSpeakers() }
        hideIf("openCalibrationScreen") { !isBinauralSpeakers() }
        addDependency("mufflingStrength", "distanceMuffling")
        addDependency("reverbStrength", "distantReverb")
        addDependency("blockOcclusion", "enabled")
        addDependency("projectileDoppler", "projectileAudio")
        addDependency("projectileRange", "projectileAudio")
        addDependency("projectileVolume", "projectileAudio")
        addDependency("projectileOverlayVolume", "projectileAudio")
        addDependency("fireballThrowSound", "enabled")
        addDependency("footstepBoost", "enabled")
        addDependency("remotePlayerFootsteps", "enabled")
        addDependency("remoteBlocksAndCombat", "enabled")
        addDependency("distantExplosionDetection", "enabled")
        disableAllUnless("enabled")

        addCallback("audioOutputMode") {
            SoundFixCompat.applyOutputMode(currentOutputMode(), modEnabled = enabled)
            AudioModeHud.refreshAll()
        }
        addCallback("enabled") {
            SoundFixCompat.applyOutputMode(currentOutputMode(), modEnabled = enabled)
            AudioModeHud.refreshAll()
        }
        addCallback("cycleOutputModeBind") {
            refreshCycleOutputModeBind()
        }
    }
}
