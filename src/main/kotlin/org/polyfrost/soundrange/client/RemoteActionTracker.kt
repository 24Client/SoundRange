package org.polyfrost.soundrange.client

import net.minecraft.block.Block
import net.minecraft.block.Blocks
import net.minecraft.block.material.Material
import net.minecraft.block.state.BlockState
import net.minecraft.client.Minecraft
import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity
import net.minecraft.client.sound.instance.SimpleSoundInstance
import net.minecraft.client.world.ClientWorld
import net.minecraft.entity.Entity
import net.minecraft.resource.Identifier
import net.minecraft.util.math.BlockPos
import java.util.concurrent.ThreadLocalRandom

enum class RemoteActionKind {
    BLOCK,
    HURT,
    PROJECTILE,
}

object RemoteActionTracker {
    const val MIN_SYNTH_DISTANCE = 15.0
    const val SERVER_DEDUP_WINDOW_MS = 450L
    const val BLOCK_COOLDOWN_MS = 110L
    const val HURT_COOLDOWN_MS = 220L
    const val PROJECTILE_COOLDOWN_MS = 150L
    const val PLAYER_REACH_RADIUS = 6.8

    private const val ENTITY_TYPE_TNT = 50
    private const val ENTITY_TYPE_ARROW = 60
    private const val ENTITY_TYPE_FIREBALL = 63
    private const val ENTITY_TYPE_SMALL_FIREBALL = 64

    private data class PendingFireballLaunch(
        val x: Double,
        val y: Double,
        val z: Double,
        var ticksRemaining: Int = 1,
    )

    private val recentServerBlock = ArrayDeque<RecentSoundMarker>()
    private val recentServerHurt = ArrayDeque<RecentSoundMarker>()
    private val recentServerProjectile = ArrayDeque<RecentSoundMarker>()
    private val recentServerFireball = ArrayDeque<RecentSoundMarker>()
    private val recentSynthBlock = ArrayDeque<RecentSoundMarker>()
    private val recentSynthHurt = ArrayDeque<RecentSoundMarker>()
    private val recentSynthProjectile = ArrayDeque<RecentSoundMarker>()
    private val pendingFireballLaunches = ArrayDeque<PendingFireballLaunch>()

    @JvmStatic
    fun reset() {
        recentServerBlock.clear()
        recentServerHurt.clear()
        recentServerProjectile.clear()
        recentServerFireball.clear()
        recentSynthBlock.clear()
        recentSynthHurt.clear()
        recentSynthProjectile.clear()
        pendingFireballLaunches.clear()
    }

    @JvmStatic
    fun recordServerSound(rawSoundId: String?, x: Double, y: Double, z: Double, nowMs: Long = System.currentTimeMillis()) {
        val id = SoundRangeEngine.normalizeSoundId(rawSoundId)
        if (id.isEmpty()) return
        when {
            id.startsWith("dig.") -> pushMarker(recentServerBlock, x, y, z, nowMs, SERVER_DEDUP_WINDOW_MS)
            id.endsWith(".hurt") || id.contains(".hurt.") -> pushMarker(recentServerHurt, x, y, z, nowMs, SERVER_DEDUP_WINDOW_MS)
            id == "mob.ghast.fireball" -> {
                pushMarker(recentServerFireball, x, y, z, nowMs, SERVER_DEDUP_WINDOW_MS)
                pushMarker(recentServerProjectile, x, y, z, nowMs, SERVER_DEDUP_WINDOW_MS)
            }
            id == "random.bow" || id == "game.tnt.primed" ->
                pushMarker(recentServerProjectile, x, y, z, nowMs, SERVER_DEDUP_WINDOW_MS)
        }
    }

    /**
     * Pure range & deduplication check used for distant block, hurt, and projectile sound synthesis.
     */
    @JvmStatic
    fun shouldSynthesize(
        kind: RemoteActionKind,
        x: Double,
        y: Double,
        z: Double,
        distance: Double,
        maxRange: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (distance < MIN_SYNTH_DISTANCE || distance >= maxRange) return false

        val serverQueue: ArrayDeque<RecentSoundMarker>
        val synthQueue: ArrayDeque<RecentSoundMarker>
        val serverRadius: Double
        val synthRadius: Double
        val synthCooldownMs: Long

        when (kind) {
            RemoteActionKind.BLOCK -> {
                serverQueue = recentServerBlock
                synthQueue = recentSynthBlock
                serverRadius = 4.0
                synthRadius = 3.0
                synthCooldownMs = BLOCK_COOLDOWN_MS
            }
            RemoteActionKind.HURT -> {
                serverQueue = recentServerHurt
                synthQueue = recentSynthHurt
                serverRadius = 3.5
                synthRadius = 2.5
                synthCooldownMs = HURT_COOLDOWN_MS
            }
            RemoteActionKind.PROJECTILE -> {
                serverQueue = recentServerProjectile
                synthQueue = recentSynthProjectile
                serverRadius = 4.5
                synthRadius = 3.0
                synthCooldownMs = PROJECTILE_COOLDOWN_MS
            }
        }

        if (hasMarkerNear(serverQueue, x, y, z, serverRadius, nowMs, SERVER_DEDUP_WINDOW_MS)) {
            return false
        }
        if (hasMarkerNear(synthQueue, x, y, z, synthRadius, nowMs, synthCooldownMs)) {
            return false
        }
        pushMarker(synthQueue, x, y, z, nowMs, synthCooldownMs)
        return true
    }

    @JvmStatic
    fun onBlockStateFromPacket(world: ClientWorld, pos: BlockPos, newState: BlockState?) {
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.remoteBlocksAndCombat) return
        if (newState == null) return

        val oldBlock = world.getBlockState(pos).block
        val newBlock = newState.block
        if (oldBlock === newBlock) return

        val isPlace = isAirLike(oldBlock) && isSoundBlock(newBlock)
        val isBreak = isSoundBlock(oldBlock) && isAirLike(newBlock)
        if (!isPlace && !isBreak) return

        val mc = Minecraft.getInstance() ?: return
        val camera = mc.camera ?: mc.player ?: return
        val bx = pos.x + 0.5
        val by = pos.y + 0.5
        val bz = pos.z + 0.5
        val distance = camera.distanceTo(bx, by, bz)
        val maxRange = SoundRangeConfig.localActionRange.toDouble()
        if (distance < MIN_SYNTH_DISTANCE || distance >= maxRange) return

        // Require a real remote player near the changed block so explosions/resets/physics never spam
        if (!hasNearbyRemotePlayer(world, bx, by, bz)) return

        if (!shouldSynthesize(RemoteActionKind.BLOCK, bx, by, bz, distance, maxRange)) return

        val targetBlock = if (isPlace) newBlock else oldBlock
        val sounds = targetBlock.sounds ?: return
        val soundName = if (isPlace) sounds.placeSound else sounds.breakSound
        val volume = ((sounds.volume + 1.0f) / 2.0f).coerceIn(0.4f, 1.0f)
        val pitch = sounds.pitch * (0.76f + ThreadLocalRandom.current().nextFloat() * 0.10f)

        mc.soundManager.play(
            SimpleSoundInstance(
                Identifier(soundName),
                volume,
                pitch,
                bx.toFloat(),
                by.toFloat(),
                bz.toFloat(),
            ),
        )
    }

    @JvmStatic
    fun onEntityHurtEvent(world: ClientWorld, entity: Entity?) {
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.remoteBlocksAndCombat) return
        val remote = entity as? RemoteClientPlayerEntity ?: return
        if (remote.removed || !remote.isAlive || remote.isSpectator) return

        val mc = Minecraft.getInstance() ?: return
        val netHandler = mc.networkHandler
        if (netHandler != null && netHandler.getOnlinePlayer(remote.uuid) == null) return

        val camera = mc.camera ?: mc.player ?: return
        val distance = camera.distanceTo(remote.x, remote.y, remote.z)
        val maxRange = SoundRangeConfig.localActionRange.toDouble()
        if (!shouldSynthesize(RemoteActionKind.HURT, remote.x, remote.y, remote.z, distance, maxRange)) return

        val pitch = 0.90f + ThreadLocalRandom.current().nextFloat() * 0.20f
        mc.soundManager.play(
            SimpleSoundInstance(
                Identifier("game.player.hurt"),
                1.0f,
                pitch,
                remote.x.toFloat(),
                (remote.y + 0.9).toFloat(),
                remote.z.toFloat(),
            ),
        )
    }

    /**
     * Pure check for whether a deferred fireball launch sound should be synthesized (works at ALL distances
     * from 0 up to maxRange so servers like Hypixel that omit mob.ghast.fireball still get a launch sound,
     * while deduplicating cleanly against servers that DO send mob.ghast.fireball in the same tick).
     */
    @JvmStatic
    fun shouldSynthesizeFireballLaunch(
        x: Double,
        y: Double,
        z: Double,
        distance: Double,
        maxRange: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (distance < 0.0 || distance >= maxRange) return false
        if (hasMarkerNear(recentServerFireball, x, y, z, 5.5, nowMs, SERVER_DEDUP_WINDOW_MS)) {
            return false
        }
        if (hasMarkerNear(recentSynthProjectile, x, y, z, 3.0, nowMs, PROJECTILE_COOLDOWN_MS)) {
            return false
        }
        pushMarker(recentSynthProjectile, x, y, z, nowMs, PROJECTILE_COOLDOWN_MS)
        return true
    }

    @JvmStatic
    fun onClientWorldTick() {
        if (pendingFireballLaunches.isEmpty()) return
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.fireballThrowSound) {
            pendingFireballLaunches.clear()
            return
        }
        val mc = Minecraft.getInstance() ?: return
        val camera = mc.camera ?: mc.player ?: return
        val maxRange = SoundRangeConfig.combatRange.toDouble()
        val nowMs = System.currentTimeMillis()

        val remaining = ArrayDeque<PendingFireballLaunch>()
        while (pendingFireballLaunches.isNotEmpty()) {
            val item = pendingFireballLaunches.removeFirst()
            if (item.ticksRemaining > 0) {
                item.ticksRemaining--
                remaining.addLast(item)
                continue
            }
            val distance = camera.distanceTo(item.x, item.y, item.z)
            if (shouldSynthesizeFireballLaunch(item.x, item.y, item.z, distance, maxRange, nowMs)) {
                val pitch = 0.88f + ThreadLocalRandom.current().nextFloat() * 0.24f
                mc.soundManager.play(
                    SimpleSoundInstance(
                        Identifier("mob.ghast.fireball"),
                        1.0f,
                        pitch,
                        item.x.toFloat(),
                        item.y.toFloat(),
                        item.z.toFloat(),
                    ),
                )
            }
        }
        while (remaining.isNotEmpty()) {
            pendingFireballLaunches.addLast(remaining.removeFirst())
        }
    }

    @JvmStatic
    fun onAddEntityPacket(entityType: Int, rawX: Int, rawY: Int, rawZ: Int) {
        if (!SoundRangeConfig.enabled) return

        val wx = rawX / 32.0
        val wy = rawY / 32.0
        val wz = rawZ / 32.0

        // Fireballs: defer by 1 tick so servers that send mob.ghast.fireball in the same tick don't double-play,
        // while servers that omit the fireball launch sound (e.g. Hypixel BedWars) still play it at any distance.
        if (entityType == ENTITY_TYPE_FIREBALL || entityType == ENTITY_TYPE_SMALL_FIREBALL) {
            if (!SoundRangeConfig.fireballThrowSound) return
            pendingFireballLaunches.addLast(PendingFireballLaunch(wx, wy, wz, ticksRemaining = 1))
            while (pendingFireballLaunches.size > 32) {
                pendingFireballLaunches.removeFirst()
            }
            return
        }

        if (!SoundRangeConfig.remoteBlocksAndCombat) return

        val soundName = when (entityType) {
            ENTITY_TYPE_ARROW -> "random.bow"
            ENTITY_TYPE_TNT -> "game.tnt.primed"
            else -> return
        }

        val mc = Minecraft.getInstance() ?: return
        val camera = mc.camera ?: mc.player ?: return
        val distance = camera.distanceTo(wx, wy, wz)
        val maxRange = SoundRangeConfig.combatRange.toDouble()
        if (!shouldSynthesize(RemoteActionKind.PROJECTILE, wx, wy, wz, distance, maxRange)) return

        val pitch = if (entityType == ENTITY_TYPE_TNT) {
            1.0f
        } else {
            0.88f + ThreadLocalRandom.current().nextFloat() * 0.24f
        }

        mc.soundManager.play(
            SimpleSoundInstance(
                Identifier(soundName),
                1.0f,
                pitch,
                wx.toFloat(),
                wy.toFloat(),
                wz.toFloat(),
            ),
        )
    }

    private fun hasNearbyRemotePlayer(world: ClientWorld, x: Double, y: Double, z: Double): Boolean {
        val mc = Minecraft.getInstance()
        val netHandler = mc?.networkHandler
        val r2 = PLAYER_REACH_RADIUS * PLAYER_REACH_RADIUS
        for (entity in world.players) {
            val remote = entity as? RemoteClientPlayerEntity ?: continue
            if (remote.removed || !remote.isAlive || remote.isSpectator) continue
            if (netHandler != null && netHandler.getOnlinePlayer(remote.uuid) == null) continue
            val dx = remote.x - x
            val dy = (remote.y + 1.0) - y
            val dz = remote.z - z
            if (dx * dx + dy * dy + dz * dz <= r2) {
                return true
            }
        }
        return false
    }

    private fun isAirLike(block: Block?): Boolean {
        if (block == null || block === Blocks.AIR) return true
        val mat = block.material
        return mat === Material.AIR || mat === Material.WATER || mat === Material.LAVA || mat === Material.FIRE
    }

    private fun isSoundBlock(block: Block?): Boolean {
        if (block == null || block === Blocks.AIR) return false
        val mat = block.material
        if (mat === Material.AIR || mat === Material.WATER || mat === Material.LAVA || mat === Material.FIRE) return false
        return block.sounds != null
    }

    private fun pushMarker(
        queue: ArrayDeque<RecentSoundMarker>,
        x: Double,
        y: Double,
        z: Double,
        nowMs: Long,
        windowMs: Long,
    ) {
        prune(queue, nowMs, windowMs)
        queue.addLast(RecentSoundMarker(x, y, z, nowMs))
        while (queue.size > 64) {
            queue.removeFirst()
        }
    }

    private fun hasMarkerNear(
        queue: ArrayDeque<RecentSoundMarker>,
        x: Double,
        y: Double,
        z: Double,
        radius: Double,
        nowMs: Long,
        windowMs: Long,
    ): Boolean {
        prune(queue, nowMs, windowMs)
        val r2 = radius * radius
        for (m in queue) {
            val dx = m.x - x
            val dy = m.y - y
            val dz = m.z - z
            if (dx * dx + dy * dy + dz * dz <= r2) {
                return true
            }
        }
        return false
    }

    private fun prune(queue: ArrayDeque<RecentSoundMarker>, nowMs: Long, windowMs: Long) {
        while (queue.isNotEmpty() && nowMs - queue.first().timestampMs > windowMs) {
            queue.removeFirst()
        }
    }
}
