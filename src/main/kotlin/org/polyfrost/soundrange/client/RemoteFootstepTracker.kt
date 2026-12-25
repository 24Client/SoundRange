package org.polyfrost.soundrange.client

import net.minecraft.block.Block
import net.minecraft.block.Blocks
import net.minecraft.block.material.Material
import net.minecraft.client.Minecraft
import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity
import net.minecraft.client.sound.instance.SimpleSoundInstance
import net.minecraft.client.world.ClientWorld
import net.minecraft.resource.Identifier
import net.minecraft.util.math.BlockPos
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

data class RemotePlayerMotionState(
    var lastX: Double,
    var lastY: Double,
    var lastZ: Double,
    var stepAccumulator: Double = 0.0,
    var airborneTicks: Int = 0,
    var peakAirY: Double = lastY,
    var lastStepTimeMs: Long = 0L,
    var lastSeenTick: Long = 0L,
)

data class RecentSoundMarker(
    val x: Double,
    val y: Double,
    val z: Double,
    val timestampMs: Long,
)

enum class StepTrigger {
    NONE,
    WALK,
    LAND,
}

object RemoteFootstepTracker {
    // Vanilla server broadcasts step.* (vol 0.15) within 16 blocks; keep a small buffer so we never overlap.
    const val MIN_SYNTH_DISTANCE = 15.0
    const val STRIDE_BLOCKS = 1.67
    const val MIN_STEP_INTERVAL_MS = 220L
    const val SERVER_DEDUP_WINDOW_MS = 550L
    const val SERVER_DEDUP_RADIUS = 3.2
    const val MAX_TELEPORT_DELTA = 4.0
    const val MIN_MOVE_EPSILON = 0.025
    const val MAX_PLAYERS_PER_TICK = 8
    const val MIN_AIRBORNE_TICKS_FOR_LAND = 3

    private val playerStates = HashMap<UUID, RemotePlayerMotionState>()
    private val recentServerSteps = ArrayDeque<RecentSoundMarker>()
    private var tickCounter = 0L
    private var lastWorldRef: ClientWorld? = null

    @JvmStatic
    fun reset() {
        playerStates.clear()
        recentServerSteps.clear()
        tickCounter = 0L
        lastWorldRef = null
    }

    @JvmStatic
    fun recordServerFootstep(x: Double, y: Double, z: Double, nowMs: Long = System.currentTimeMillis()) {
        pruneServerSteps(nowMs)
        recentServerSteps.addLast(RecentSoundMarker(x, y, z, nowMs))
        while (recentServerSteps.size > 64) {
            recentServerSteps.removeFirst()
        }
    }

    @JvmStatic
    fun hasRecentServerFootstepNear(x: Double, y: Double, z: Double, nowMs: Long = System.currentTimeMillis()): Boolean {
        pruneServerSteps(nowMs)
        val r2 = SERVER_DEDUP_RADIUS * SERVER_DEDUP_RADIUS
        for (marker in recentServerSteps) {
            val dx = marker.x - x
            val dy = marker.y - y
            val dz = marker.z - z
            if (dx * dx + dy * dy + dz * dz <= r2) {
                return true
            }
        }
        return false
    }

    private fun pruneServerSteps(nowMs: Long) {
        while (recentServerSteps.isNotEmpty() && nowMs - recentServerSteps.first().timestampMs > SERVER_DEDUP_WINDOW_MS) {
            recentServerSteps.removeFirst()
        }
    }

    /**
     * Pure state update for one remote player tick. Returns whether a walk step or landing step should play.
     */
    @JvmStatic
    fun updateMotionState(
        state: RemotePlayerMotionState,
        x: Double,
        y: Double,
        z: Double,
        onGround: Boolean,
        sneaking: Boolean,
        nowMs: Long,
        currentTick: Long,
    ): StepTrigger {
        val dx = x - state.lastX
        val dy = y - state.lastY
        val dz = z - state.lastZ
        val horizDist = hypot(dx, dz)
        val totalDist = sqrt(dx * dx + dy * dy + dz * dz)

        state.lastX = x
        state.lastY = y
        state.lastZ = z
        state.lastSeenTick = currentTick

        // Ignore teleports / respawns / lag snaps
        if (totalDist > MAX_TELEPORT_DELTA) {
            state.stepAccumulator = 0.0
            state.airborneTicks = 0
            state.peakAirY = y
            return StepTrigger.NONE
        }

        if (sneaking) {
            state.stepAccumulator = 0.0
            state.airborneTicks = 0
            state.peakAirY = y
            return StepTrigger.NONE
        }

        if (!onGround) {
            state.airborneTicks++
            state.peakAirY = max(state.peakAirY, y)
            return StepTrigger.NONE
        }

        val wasAirborne = state.airborneTicks >= MIN_AIRBORNE_TICKS_FOR_LAND
        val dropHeight = state.peakAirY - y
        state.airborneTicks = 0
        state.peakAirY = y

        val canPlayNow = nowMs - state.lastStepTimeMs >= MIN_STEP_INTERVAL_MS

        if (wasAirborne && dropHeight >= 0.4 && canPlayNow) {
            state.stepAccumulator = 0.0
            state.lastStepTimeMs = nowMs
            return StepTrigger.LAND
        }

        if (horizDist >= MIN_MOVE_EPSILON) {
            state.stepAccumulator += horizDist
            if (state.stepAccumulator >= STRIDE_BLOCKS && canPlayNow) {
                state.stepAccumulator %= STRIDE_BLOCKS
                state.lastStepTimeMs = nowMs
                return StepTrigger.WALK
            }
        }

        return StepTrigger.NONE
    }

    @JvmStatic
    fun onClientWorldTick(world: ClientWorld) {
        if (world !== lastWorldRef) {
            reset()
            DistantExplosionTracker.reset()
            RemoteActionTracker.reset()
            lastWorldRef = world
        }
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.remotePlayerFootsteps) {
            return
        }

        val mc = Minecraft.getInstance() ?: return
        val localPlayer = mc.player ?: return
        val camera = mc.camera ?: localPlayer
        val maxRange = SoundRangeConfig.footstepRange.toDouble()
        if (maxRange <= MIN_SYNTH_DISTANCE) {
            return
        }

        tickCounter++
        val nowMs = System.currentTimeMillis()
        val netHandler = mc.networkHandler

        data class Candidate(
            val player: RemoteClientPlayerEntity,
            val distSq: Double,
            val trigger: StepTrigger,
        )

        val candidates = ArrayList<Candidate>()
        val minDistSq = MIN_SYNTH_DISTANCE * MIN_SYNTH_DISTANCE
        val maxDistSq = maxRange * maxRange

        for (entity in world.players) {
            val remote = entity as? RemoteClientPlayerEntity ?: continue
            if (remote.removed || !remote.isAlive) continue
            if (remote.isSpectator || remote.abilities.flying) continue

            // Filter out fake NPCs / shopkeepers / bots that aren't real online players on multiplayer servers
            if (netHandler != null && netHandler.getOnlinePlayer(remote.uuid) == null) {
                continue
            }

            val state = playerStates.getOrPut(remote.uuid) {
                RemotePlayerMotionState(remote.x, remote.y, remote.z, lastSeenTick = tickCounter)
            }

            val trigger = updateMotionState(
                state = state,
                x = remote.x,
                y = remote.y,
                z = remote.z,
                onGround = remote.onGround,
                sneaking = remote.isSneaking,
                nowMs = nowMs,
                currentTick = tickCounter,
            )

            if (trigger == StepTrigger.NONE) continue

            val distSq = camera.squaredDistanceTo(remote.x, remote.y, remote.z)
            if (distSq < minDistSq || distSq > maxDistSq) continue

            if (hasRecentServerFootstepNear(remote.x, remote.y, remote.z, nowMs)) continue

            candidates.add(Candidate(remote, distSq, trigger))
        }

        // Periodically prune players who left render distance
        if (tickCounter % 40L == 0L && playerStates.isNotEmpty()) {
            val cutoff = tickCounter - 60L
            playerStates.entries.removeIf { it.value.lastSeenTick < cutoff }
        }

        if (candidates.isEmpty()) return

        if (candidates.size > MAX_PLAYERS_PER_TICK) {
            candidates.sortBy { it.distSq }
        }

        val count = minOf(candidates.size, MAX_PLAYERS_PER_TICK)
        for (i in 0 until count) {
            val c = candidates[i]
            val stepSound = resolveStepSound(world, c.player.x, c.player.y, c.player.z) ?: continue
            val pitchJitter = 0.94f + ThreadLocalRandom.current().nextFloat() * 0.12f
            val baseVol = if (c.trigger == StepTrigger.LAND) 0.19f else 0.15f
            val instance = SimpleSoundInstance(
                Identifier(stepSound),
                baseVol,
                pitchJitter,
                c.player.x.toFloat(),
                c.player.y.toFloat(),
                c.player.z.toFloat(),
            )
            mc.soundManager.play(instance)
        }
    }

    private fun resolveStepSound(world: ClientWorld, x: Double, y: Double, z: Double): String? {
        val bx = floorInt(x)
        val bz = floorInt(z)

        // Check ladder / vine at player feet first
        val feetPos = BlockPos(bx, floorInt(y + 0.1), bz)
        val feetBlock = world.getBlockState(feetPos).block
        if (feetBlock === Blocks.LADDER) {
            return feetBlock.sounds.stepSound
        }

        // Check block directly under feet (handles full blocks, wool, slabs, snow layers)
        val belowPos = BlockPos(bx, floorInt(y - 0.2), bz)
        val belowBlock = world.getBlockState(belowPos).block
        if (isWalkableSoundBlock(belowBlock)) {
            return belowBlock.sounds.stepSound
        }

        // Fallback slightly deeper for edges/stairs/carpets
        val deeperPos = BlockPos(bx, floorInt(y - 0.55), bz)
        val deeperBlock = world.getBlockState(deeperPos).block
        if (isWalkableSoundBlock(deeperBlock)) {
            return deeperBlock.sounds.stepSound
        }

        return null
    }

    private fun isWalkableSoundBlock(block: Block?): Boolean {
        if (block == null || block === Blocks.AIR) return false
        val mat = block.material
        if (mat === Material.AIR || mat === Material.WATER || mat === Material.LAVA) return false
        return block.sounds != null
    }

    private fun floorInt(v: Double): Int {
        val i = v.toInt()
        return if (v < i) i - 1 else i
    }
}
