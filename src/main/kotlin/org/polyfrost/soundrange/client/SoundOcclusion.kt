package org.polyfrost.soundrange.client

import net.minecraft.block.Block
import net.minecraft.block.Blocks
import net.minecraft.block.material.Material
import net.minecraft.client.Minecraft
import net.minecraft.util.math.BlockPos
import net.minecraft.world.World
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

object SoundOcclusion {
    const val MAX_OCCLUSION_SCORE = 4.0
    private const val MAX_RAY_DISTANCE = 44.0
    private const val STEP_SIZE = 0.5
    private const val START_OFFSET = 0.35
    private const val END_MARGIN = 0.85

    /**
     * Traces a lightweight straight ray from the listener eye to the sound position and returns
     * an occlusion score in [0.0, MAX_OCCLUSION_SCORE] representing solid floors/walls in between.
     */
    @JvmStatic
    fun measureOcclusion(
        listenerX: Double,
        listenerY: Double,
        listenerZ: Double,
        soundX: Double,
        soundY: Double,
        soundZ: Double,
        isFootstep: Boolean,
    ): Double {
        if (!SoundRangeConfig.blockOcclusion) return 0.0
        val mc = Minecraft.getInstance() ?: return 0.0
        val world = mc.world ?: return 0.0

        // Raise footstep target slightly above the floor block so same-level bridges never self-occlude
        val targetY = if (isFootstep) soundY + 0.55 else soundY
        return traceRay(world, listenerX, listenerY, listenerZ, soundX, targetY, soundZ)
    }

    private fun traceRay(
        world: World,
        x0: Double,
        y0: Double,
        z0: Double,
        x1: Double,
        y1: Double,
        z1: Double,
    ): Double {
        val dx = x1 - x0
        val dy = y1 - y0
        val dz = z1 - z0
        val totalDist = sqrt(dx * dx + dy * dy + dz * dz)
        val traceDist = min(totalDist - END_MARGIN, MAX_RAY_DISTANCE)
        if (traceDist <= START_OFFSET) return 0.0

        val invDist = 1.0 / totalDist
        val dirX = dx * invDist
        val dirY = dy * invDist
        val dirZ = dz * invDist

        var occlusion = 0.0
        var lastBx = Int.MIN_VALUE
        var lastBy = Int.MIN_VALUE
        var lastBz = Int.MIN_VALUE

        val steps = ceil((traceDist - START_OFFSET) / STEP_SIZE).toInt()
        for (i in 0..steps) {
            val dist = min(START_OFFSET + i * STEP_SIZE, traceDist)
            val bx = floorInt(x0 + dirX * dist)
            val by = floorInt(y0 + dirY * dist)
            val bz = floorInt(z0 + dirZ * dist)

            if (bx == lastBx && by == lastBy && bz == lastBz) continue
            lastBx = bx
            lastBy = by
            lastBz = bz

            if (by < 0 || by > 255) continue
            val pos = BlockPos(bx, by, bz)
            val state = world.getBlockState(pos)
            val block = state.block
            val weight = blockOcclusionWeight(block)
            if (weight > 0.0) {
                occlusion += weight
                if (occlusion >= MAX_OCCLUSION_SCORE) {
                    return MAX_OCCLUSION_SCORE
                }
            }
        }
        return occlusion
    }

    private fun blockOcclusionWeight(block: Block?): Double {
        if (block == null || block === Blocks.AIR) return 0.0
        val mat = block.material
        if (mat === Material.AIR ||
            mat === Material.WATER ||
            mat === Material.LAVA ||
            mat === Material.PLANT ||
            mat === Material.REPLACEABLE_PLANT ||
            mat === Material.DECORATION ||
            mat === Material.FIRE ||
            mat === Material.PORTAL ||
            mat === Material.BARRIER ||
            mat === Material.COBWEB
        ) {
            return 0.0
        }
        if (mat === Material.GLASS || mat === Material.LEAVES || mat === Material.ICE) {
            return 0.45
        }
        if (!block.isOpaque) {
            // Slabs, stairs, chests, fences partially occlude
            return if (mat.blocksMovement()) 0.55 else 0.0
        }
        return when (mat) {
            Material.STONE, Material.IRON, Material.ANVIL -> 1.35
            else -> 1.0
        }
    }

    private fun floorInt(v: Double): Int {
        val i = v.toInt()
        return if (v < i) i - 1 else i
    }
}
