package org.polyfrost.soundrange.test

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.server.Bootstrap
import net.ornithemc.osl.entrypoints.api.ModInitializer
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.spongepowered.asm.mixin.MixinEnvironment
import org.spongepowered.asm.mixin.MixinEnvironment.Option
import org.spongepowered.asm.mixin.transformer.IMixinTransformer

class MixinTest {
    companion object {
        @JvmStatic
        @BeforeAll
        fun setupEnvironment() {
            FabricLoader.getInstance().invokeEntrypoints(
                ModInitializer.ENTRYPOINT_KEY,
                ModInitializer::class.java,
                ModInitializer::init,
            )
            Bootstrap.bootStrap()
        }
    }

    @Test
    fun `mixins load and apply cleanly`() {
        val environment = MixinEnvironment.getCurrentEnvironment()
        Assertions.assertInstanceOf(
            IMixinTransformer::class.java,
            environment.activeTransformer,
        )
        environment.setOption(Option.REFMAP_REMAP, false)
        environment.audit()
    }
}
