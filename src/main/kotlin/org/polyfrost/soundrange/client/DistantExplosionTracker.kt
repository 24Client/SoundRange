package org.polyfrost.soundrange.client

import net.minecraft.client.Minecraft
import net.minecraft.client.sound.instance.SimpleSoundInstance
import net.minecraft.resource.Identifier
import java.util.concurrent.ThreadLocalRandom

object DistantExplosionTracker {
    // Vanilla servers broadcast ExplosionS2CPacket / random.explode within ~64 blocks.
    const val MIN_SYNTH_DISTANCE = 54.0
    const val DEDUP_WINDOW_MS = 400L
    const val DEDUP_RADIUS = 14.0

    private val recentExplosions = ArrayDeque<RecentSoundMarker>()

    @JvmStatic
    fun reset() {
        recentExplosions.clear()
    }

    @JvmStatic
    fun recordExplosionSound(x: Double, y: Double, z: Double, nowMs: Long = System.currentTimeMillis()) {
        prune(nowMs)
        recentExplosions.addLast(RecentSoundMarker(x, y, z, nowMs))
        while (recentExplosions.size > 32) {
            recentExplosions.removeFirst()
        }
    }

    /**
     * Pure dedup & range check used before synthesizing a distant explosion sound.
     * Records the marker if accepted so clustered explosion particles only trigger one boom.
     */
    @JvmStatic
    fun shouldSynthesize(
        x: Double,
        y: Double,
        z: Double,
        distance: Double,
        maxRange: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (distance < MIN_SYNTH_DISTANCE || distance >= maxRange) {
            return false
        }
        prune(nowMs)
        val r2 = DEDUP_RADIUS * DEDUP_RADIUS
        for (marker in recentExplosions) {
            val dx = marker.x - x
            val dy = marker.y - y
            val dz = marker.z - z
            if (dx * dx + dy * dy + dz * dz <= r2) {
                return false
            }
        }
        recordExplosionSound(x, y, z, nowMs)
        return true
    }

    @JvmStatic
    fun onPotentialDistantExplosion(x: Double, y: Double, z: Double) {
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.distantExplosionDetection) {
            return
        }
        val mc = Minecraft.getInstance() ?: return
        val camera = mc.camera ?: mc.player ?: return
        val distance = camera.distanceTo(x, y, z)
        val maxRange = SoundRangeConfig.loudRange.toDouble()

        if (!shouldSynthesize(x, y, z, distance, maxRange)) {
            return
        }

        val pitch = (1.0f + (ThreadLocalRandom.current().nextFloat() - ThreadLocalRandom.current().nextFloat()) * 0.2f) * 0.7f
        val instance = SimpleSoundInstance(
            Identifier("random.explode"),
            4.0f,
            pitch,
            x.toFloat(),
            y.toFloat(),
            z.toFloat(),
        )
        mc.soundManager.play(instance)
    }

    private fun prune(nowMs: Long) {
        while (recentExplosions.isNotEmpty() && nowMs - recentExplosions.first().timestampMs > DEDUP_WINDOW_MS) {
            recentExplosions.removeFirst()
        }
    }
}
