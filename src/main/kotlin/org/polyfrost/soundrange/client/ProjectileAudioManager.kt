package org.polyfrost.soundrange.client

import io.github.moehreag.soundfix.sounds.JOrbisAudioStream
import net.minecraft.client.Minecraft
import net.minecraft.client.world.ClientWorld
import net.minecraft.entity.Entity
import net.minecraft.entity.PrimedTntEntity
import net.minecraft.entity.projectile.ArrowEntity
import net.minecraft.entity.projectile.EggEntity
import net.minecraft.entity.projectile.EnderPearlEntity
import net.minecraft.entity.projectile.ExperienceBottleEntity
import net.minecraft.entity.projectile.FireballEntity
import net.minecraft.entity.projectile.PotionEntity
import net.minecraft.entity.projectile.SmallFireballEntity
import net.minecraft.entity.projectile.SnowballEntity
import net.minecraft.entity.projectile.WitherSkullEntity
import net.minecraft.resource.Identifier
import net.minecraft.util.math.Vec3d
import org.apache.logging.log4j.LogManager
import org.lwjgl.openal.AL
import org.lwjgl.openal.AL10
import java.util.EnumMap
import java.util.concurrent.Executor
import kotlin.math.sqrt

private class ProjectileAlSource(
    val source: Int,
) : SoundRangeChannel {
    private var filterId = 0
    private var sendFilterId = 0

    override fun `soundrange$getSource`(): Int = source
    override fun `soundrange$getFilterId`(): Int = filterId
    override fun `soundrange$setFilterId`(filterId: Int) {
        this.filterId = filterId
    }
    override fun `soundrange$getSendFilterId`(): Int = sendFilterId
    override fun `soundrange$setSendFilterId`(sendFilterId: Int) {
        this.sendFilterId = sendFilterId
    }
    override fun `soundrange$cleanupFilter`() {
        SoundRangeOpenAL.cleanupChannelFilter(this)
    }
}

private class ProjectileVoice(
    val kind: ProjectileKind,
    val baseSource: ProjectileAlSource,
    var overlaySource: ProjectileAlSource? = null,
)

private data class TrackedProjectileMotion(
    val kind: ProjectileKind,
    var x: Double,
    var y: Double,
    var z: Double,
    var vx: Double,
    var vy: Double,
    var vz: Double,
    var occlusion: Double,
    var lastTick: Long,
)

private data class ProjectileVoiceFrame(
    val entityId: Int,
    val kind: ProjectileKind,
    val x: Double,
    val y: Double,
    val z: Double,
    val gain: Float,
    val overlayGain: Float,
    val overlayGainHF: Float,
    val pitch: Float,
    val gainHF: Float,
    val reverbSend: Float,
)

object ProjectileAudioManager {
    private val LOGGER = LogManager.getLogger("SoundRange/Projectiles")
    private const val MAX_CONCURRENT_VOICES = 12
    private const val AL_SOURCE_SPATIALIZE_SOFT = 0x1214

    // Client-thread state
    private val trackedMotions = HashMap<Int, TrackedProjectileMotion>()
    private var lastTickCounter = 0L
    private var lastTickTimeNs = 0L
    private var lastWorldRef: ClientWorld? = null
    private var lastListenerX = 0.0
    private var lastListenerY = 0.0
    private var lastListenerZ = 0.0
    private var listenerVx = 0.0
    private var listenerVy = 0.0
    private var listenerVz = 0.0
    private var hasListenerPrev = false
    private var lastCategoryVolume = 1.0f

    // OpenAL-thread state (accessed exclusively on SoundFix's SoundEngineExecutor)
    private val baseBuffers = EnumMap<ProjectileKind, Int>(ProjectileKind::class.java)
    private val overlayBuffers = EnumMap<ProjectileKind, Int>(ProjectileKind::class.java)
    private val activeVoices = HashMap<Int, ProjectileVoice>()
    private var buffersInitialized = false

    @JvmStatic
    fun onContextReset() {
        trackedMotions.clear()
        hasListenerPrev = false
        lastWorldRef = null
        activeVoices.clear()
        baseBuffers.clear()
        overlayBuffers.clear()
        buffersInitialized = false
    }

    @JvmStatic
    fun onPausedOrStopped(executor: Executor?) {
        if (trackedMotions.isEmpty() && activeVoices.isEmpty()) return
        trackedMotions.clear()
        executor?.execute { stopAllVoicesOnAlThread() }
    }

    @JvmStatic
    fun onClientTick(listenerPos: Vec3d, categoryVolume: Float, executor: Executor) {
        val mc = Minecraft.getInstance()
        val world = mc?.world
        if (world == null || !SoundRangeConfig.enabled || !SoundRangeConfig.projectileAudio) {
            onPausedOrStopped(executor)
            lastWorldRef = world
            return
        }
        if (world !== lastWorldRef) {
            onPausedOrStopped(executor)
            lastWorldRef = world
            hasListenerPrev = false
        }

        if (hasListenerPrev) {
            val instVx = (listenerPos.x - lastListenerX) * 20.0
            val instVy = (listenerPos.y - lastListenerY) * 20.0
            val instVz = (listenerPos.z - lastListenerZ) * 20.0
            if (sqrt(instVx * instVx + instVy * instVy + instVz * instVz) < 80.0) {
                listenerVx = listenerVx * 0.45 + instVx * 0.55
                listenerVy = listenerVy * 0.45 + instVy * 0.55
                listenerVz = listenerVz * 0.45 + instVz * 0.55
            } else {
                listenerVx = 0.0
                listenerVy = 0.0
                listenerVz = 0.0
            }
        }
        lastListenerX = listenerPos.x
        lastListenerY = listenerPos.y
        lastListenerZ = listenerPos.z
        hasListenerPrev = true

        lastTickCounter++
        lastTickTimeNs = System.nanoTime()
        lastCategoryVolume = categoryVolume

        val params = SoundRangeConfig.projectileSnapshot()
        val maxRangeSq = params.maxRange.toDouble() * params.maxRange.toDouble()

        val entities = world.entities
        for (i in 0 until entities.size) {
            val entity = entities[i]
            if (entity.removed) continue
            if (!entity.x.isFinite() || !entity.y.isFinite() || !entity.z.isFinite()) continue
            val kind = classifyEntity(entity) ?: continue

            val dx = entity.x - listenerPos.x
            val dy = entity.y - listenerPos.y
            val dz = entity.z - listenerPos.z
            if (dx * dx + dy * dy + dz * dz > maxRangeSq * 1.35) continue

            val id = entity.networkId
            val existing = trackedMotions[id]
            val occ = SoundOcclusion.measureOcclusion(
                listenerPos.x, listenerPos.y, listenerPos.z,
                entity.x, entity.y, entity.z,
                isFootstep = false,
            )

            val safeEntVx = if (entity.velocityX.isFinite()) entity.velocityX * 20.0 else 0.0
            val safeEntVy = if (entity.velocityY.isFinite()) entity.velocityY * 20.0 else 0.0
            val safeEntVz = if (entity.velocityZ.isFinite()) entity.velocityZ * 20.0 else 0.0

            if (existing == null || existing.kind != kind) {
                trackedMotions[id] = TrackedProjectileMotion(
                    kind = kind,
                    x = entity.x,
                    y = entity.y,
                    z = entity.z,
                    vx = safeEntVx,
                    vy = safeEntVy,
                    vz = safeEntVz,
                    occlusion = occ,
                    lastTick = lastTickCounter,
                )
            } else {
                val dispVx = (entity.x - existing.x) * 20.0
                val dispVy = (entity.y - existing.y) * 20.0
                val dispVz = (entity.z - existing.z) * 20.0
                val dispSpeed = sqrt(dispVx * dispVx + dispVy * dispVy + dispVz * dispVz)

                val useVx: Double
                val useVy: Double
                val useVz: Double
                if (dispSpeed.isFinite() && dispSpeed > 0.5 && dispSpeed < 160.0) {
                    useVx = dispVx
                    useVy = dispVy
                    useVz = dispVz
                } else if (dispSpeed <= 0.5 && !entity.onGround && kind != ProjectileKind.ARROW) {
                    useVx = safeEntVx
                    useVy = safeEntVy
                    useVz = safeEntVz
                } else {
                    useVx = 0.0
                    useVy = 0.0
                    useVz = 0.0
                }

                existing.x = entity.x
                existing.y = entity.y
                existing.z = entity.z
                existing.vx = existing.vx * 0.40 + useVx * 0.60
                existing.vy = existing.vy * 0.40 + useVy * 0.60
                existing.vz = existing.vz * 0.40 + useVz * 0.60
                existing.occlusion = occ
                existing.lastTick = lastTickCounter
            }
        }

        trackedMotions.entries.removeIf { it.value.lastTick < lastTickCounter }
        pushVoicesToOpenAl(listenerPos, 0.0, categoryVolume, params, executor)
    }

    @JvmStatic
    fun onFrameUpdate(listenerPos: Vec3d, executor: Executor) {
        if (trackedMotions.isEmpty() || !SoundRangeConfig.enabled || !SoundRangeConfig.projectileAudio) {
            return
        }
        val elapsedSec = ((System.nanoTime() - lastTickTimeNs) / 1_000_000_000.0).coerceIn(0.0, 0.065)
        val params = SoundRangeConfig.projectileSnapshot()
        pushVoicesToOpenAl(listenerPos, elapsedSec, lastCategoryVolume, params, executor)
    }

    private fun pushVoicesToOpenAl(
        listenerPos: Vec3d,
        extrapolateSec: Double,
        categoryVolume: Float,
        params: ProjectileAcousticParams,
        executor: Executor,
    ) {
        if (trackedMotions.isEmpty()) {
            if (activeVoices.isNotEmpty()) {
                executor.execute { stopAllVoicesOnAlThread() }
            }
            return
        }

        data class RankedFrame(val distSq: Double, val frame: ProjectileVoiceFrame)

        val frames = ArrayList<RankedFrame>(trackedMotions.size)
        for ((id, m) in trackedMotions) {
            val px = m.x + m.vx * extrapolateSec
            val py = m.y + m.vy * extrapolateSec
            val pz = m.z + m.vz * extrapolateSec

            val state = ProjectileAcoustics.evaluate(
                kind = m.kind,
                listenerX = listenerPos.x,
                listenerY = listenerPos.y,
                listenerZ = listenerPos.z,
                listenerVx = listenerVx,
                listenerVy = listenerVy,
                listenerVz = listenerVz,
                projX = px,
                projY = py,
                projZ = pz,
                projVx = m.vx,
                projVy = m.vy,
                projVz = m.vz,
                occlusionBlocks = m.occlusion,
                categoryVolume = categoryVolume,
                params = params,
            )
            if (!state.audible) continue

            val dx = px - listenerPos.x
            val dy = py - listenerPos.y
            val dz = pz - listenerPos.z
            frames.add(
                RankedFrame(
                    distSq = dx * dx + dy * dy + dz * dz,
                    frame = ProjectileVoiceFrame(
                        entityId = id,
                        kind = m.kind,
                        x = px,
                        y = py,
                        z = pz,
                        gain = state.gain,
                        overlayGain = state.overlayGain,
                        overlayGainHF = state.overlayGainHF,
                        pitch = state.pitch,
                        gainHF = state.gainHF,
                        reverbSend = state.reverbSend,
                    ),
                ),
            )
        }

        if (frames.size > MAX_CONCURRENT_VOICES) {
            frames.sortBy { it.distSq }
        }
        val limit = minOf(frames.size, MAX_CONCURRENT_VOICES)
        val snapshot = ArrayList<ProjectileVoiceFrame>(limit)
        for (i in 0 until limit) {
            snapshot.add(frames[i].frame)
        }

        executor.execute { applyFramesOnAlThread(snapshot) }
    }

    private fun ensureBuffersOnAlThread(): Boolean {
        if (buffersInitialized) return baseBuffers.isNotEmpty()
        buffersInitialized = true
        try {
            for (kind in ProjectileKind.entries) {
                val basePcm = ProjectileSynth.synthesizeBasePcm16(kind)
                val baseId = uploadMonoBuffer(basePcm)
                if (baseId != 0) {
                    baseBuffers[kind] = baseId
                }

                if (kind.hasIdentifyingOverlay) {
                    val vanillaOverlay = loadVanillaOverlay(kind)
                    val overlayPcm = ProjectileSynth.synthesizeOverlayPcm16(kind, vanillaOverlay)
                    if (overlayPcm != null) {
                        val overlayId = uploadMonoBuffer(overlayPcm)
                        if (overlayId != 0) {
                            overlayBuffers[kind] = overlayId
                        }
                    }
                }
            }
            if (baseBuffers.isNotEmpty()) {
                LOGGER.info(
                    "Synthesized {} projectile flight bases and {} live identifying overlays",
                    baseBuffers.size,
                    overlayBuffers.size,
                )
            }
        } catch (t: Throwable) {
            LOGGER.warn("Failed to synthesize OpenAL projectile buffers", t)
            baseBuffers.clear()
            overlayBuffers.clear()
        }
        return baseBuffers.isNotEmpty()
    }

    private fun uploadMonoBuffer(pcm: ShortArray): Int {
        AL10.alGetError()
        val bufId = AL10.alGenBuffers()
        if (AL10.alGetError() != AL10.AL_NO_ERROR || bufId == 0) return 0
        val directBuf = ProjectileSynth.toDirectByteBuffer(pcm)
        AL10.alBufferData(bufId, AL10.AL_FORMAT_MONO16, directBuf, ProjectileSynth.SAMPLE_RATE)
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            AL10.alDeleteBuffers(bufId)
            return 0
        }
        return bufId
    }

    private fun applyFramesOnAlThread(frames: List<ProjectileVoiceFrame>) {
        if (frames.isEmpty()) {
            stopAllVoicesOnAlThread()
            return
        }
        if (!ensureBuffersOnAlThread()) return

        val keepIds = HashSet<Int>(frames.size * 2)
        for (f in frames) {
            keepIds.add(f.entityId)
        }

        val it = activeVoices.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.key !in keepIds) {
                destroyVoiceOnAlThread(entry.value)
                it.remove()
            }
        }

        val canSpatializeSoft = try {
            AL.getCapabilities().AL_SOFT_source_spatialize
        } catch (_: Throwable) {
            false
        }

        for (f in frames) {
            var voice = activeVoices[f.entityId]
            if (voice != null && voice.kind != f.kind) {
                destroyVoiceOnAlThread(voice)
                activeVoices.remove(f.entityId)
                voice = null
            }
            if (voice == null) {
                val baseBufId = baseBuffers[f.kind] ?: continue
                val baseSrc = createLoopingSource(baseBufId, canSpatializeSoft) ?: continue
                val overlayBufId = overlayBuffers[f.kind]
                val overlaySrc = if (overlayBufId != null && f.overlayGain > 0.0006f) {
                    createLoopingSource(overlayBufId, canSpatializeSoft)
                } else {
                    null
                }
                voice = ProjectileVoice(f.kind, baseSrc, overlaySrc)
                activeVoices[f.entityId] = voice
            }

            updateSourceOnAlThread(voice.baseSource, f.x, f.y, f.z, f.pitch, f.gain, f.gainHF, f.reverbSend)

            // Live overlay source: dynamically created/muted as the user tweaks Projectile Overlay Volume (0%-1000%)
            val overlayBufId = overlayBuffers[f.kind]
            if (overlayBufId != null && f.overlayGain > 0.0006f) {
                val overlaySrc = voice.overlaySource ?: createLoopingSource(overlayBufId, canSpatializeSoft)?.also {
                    voice.overlaySource = it
                }
                if (overlaySrc != null) {
                    updateSourceOnAlThread(overlaySrc, f.x, f.y, f.z, f.pitch, f.overlayGain, f.overlayGainHF, f.reverbSend)
                }
            } else if (voice.overlaySource != null) {
                destroySingleSource(voice.overlaySource!!)
                voice.overlaySource = null
            }
        }
    }

    private fun createLoopingSource(bufferId: Int, canSpatializeSoft: Boolean): ProjectileAlSource? {
        AL10.alGetError()
        val src = AL10.alGenSources()
        if (AL10.alGetError() != AL10.AL_NO_ERROR || src == 0) return null
        AL10.alSourcei(src, AL10.AL_BUFFER, bufferId)
        AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_TRUE)
        AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE)
        if (canSpatializeSoft) {
            AL10.alSourcei(src, AL_SOURCE_SPATIALIZE_SOFT, AL10.AL_TRUE)
        }
        return ProjectileAlSource(src)
    }

    private fun updateSourceOnAlThread(
        alSrc: ProjectileAlSource,
        x: Double,
        y: Double,
        z: Double,
        pitch: Float,
        gain: Float,
        gainHF: Float,
        reverbSend: Float,
    ) {
        AL10.alSource3f(alSrc.source, AL10.AL_POSITION, x.toFloat(), y.toFloat(), z.toFloat())
        AL10.alSourcef(alSrc.source, AL10.AL_PITCH, pitch)
        SoundRangeOpenAL.applyToChannel(alSrc, gain, gainHF, reverbSend)
        if (AL10.alGetSourcei(alSrc.source, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
            AL10.alSourcePlay(alSrc.source)
        }
    }

    private fun stopAllVoicesOnAlThread() {
        if (activeVoices.isEmpty()) return
        for (voice in activeVoices.values) {
            destroyVoiceOnAlThread(voice)
        }
        activeVoices.clear()
    }

    private fun destroyVoiceOnAlThread(voice: ProjectileVoice) {
        destroySingleSource(voice.baseSource)
        voice.overlaySource?.let { destroySingleSource(it) }
    }

    private fun destroySingleSource(alSrc: ProjectileAlSource) {
        try {
            AL10.alSourceStop(alSrc.source)
            alSrc.`soundrange$cleanupFilter`()
            AL10.alSourcei(alSrc.source, AL10.AL_BUFFER, 0)
            AL10.alDeleteSources(alSrc.source)
        } catch (t: Throwable) {
            LOGGER.debug("Error destroying projectile source {}", alSrc.source, t)
        }
    }

    private fun loadVanillaOverlay(kind: ProjectileKind): DoubleArray? {
        val resourcePath = when (kind) {
            ProjectileKind.ENDER_PEARL -> "sounds/portal/portal.ogg"
            ProjectileKind.FIREBALL -> "sounds/fire/fire.ogg"
            else -> return null
        }
        return try {
            val rm = Minecraft.getInstance()?.resourceManager ?: return null
            val resource = rm.getResource(Identifier("minecraft", resourcePath))
            resource.asStream().use { rawStream ->
                JOrbisAudioStream(rawStream).use { ogg ->
                    val format = ogg.format
                    val pcmBytes = ogg.readAll()
                    val overlay = ProjectileSynth.prepareSeamlessOverlay(
                        pcmBytes = pcmBytes,
                        sourceSampleRate = format.sampleRate,
                        channels = format.channels,
                        bigEndian = format.isBigEndian,
                    )
                    if (overlay != null) {
                        LOGGER.info("Loaded vanilla {} overlay for {} flight audio", resourcePath, kind)
                    }
                    overlay
                }
            }
        } catch (t: Throwable) {
            LOGGER.debug("Using procedural fallback for {} (could not load {})", kind, resourcePath, t)
            null
        }
    }

    private fun classifyEntity(entity: Entity): ProjectileKind? = when (entity) {
        is ArrowEntity -> ProjectileKind.ARROW
        is FireballEntity, is SmallFireballEntity, is WitherSkullEntity -> ProjectileKind.FIREBALL
        is EnderPearlEntity -> ProjectileKind.ENDER_PEARL
        is PrimedTntEntity -> if (!entity.onGround) ProjectileKind.FALLING_TNT else null
        is SnowballEntity, is EggEntity, is PotionEntity, is ExperienceBottleEntity -> ProjectileKind.THROWN_LIGHT
        else -> null
    }
}
