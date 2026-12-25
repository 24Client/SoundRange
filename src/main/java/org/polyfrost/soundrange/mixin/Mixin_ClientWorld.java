package org.polyfrost.soundrange.mixin;

import net.minecraft.block.state.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.util.math.BlockPos;
import org.polyfrost.soundrange.client.DistantExplosionTracker;
import org.polyfrost.soundrange.client.RemoteActionTracker;
import org.polyfrost.soundrange.client.RemoteFootstepTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientWorld.class)
public abstract class Mixin_ClientWorld {
    @Inject(method = "tick", at = @At("TAIL"))
    private void soundrange$onWorldTick(CallbackInfo ci) {
        RemoteFootstepTracker.onClientWorldTick((ClientWorld) (Object) this);
        RemoteActionTracker.onClientWorldTick();
    }

    @Inject(method = "setBlockStateFromPacket", at = @At("HEAD"))
    private void soundrange$onBlockStateFromPacket(BlockPos pos, BlockState state, CallbackInfoReturnable<Boolean> cir) {
        RemoteActionTracker.onBlockStateFromPacket((ClientWorld) (Object) this, pos, state);
    }

    @Inject(method = "removeEntity(Lnet/minecraft/entity/Entity;)V", at = @At("HEAD"))
    private void soundrange$onRemoveEntity(Entity entity, CallbackInfo ci) {
        if (entity instanceof PrimedTntEntity) {
            PrimedTntEntity tnt = (PrimedTntEntity) entity;
            if (tnt.fuseTimer <= 2) {
                DistantExplosionTracker.onPotentialDistantExplosion(tnt.x, tnt.y, tnt.z);
            }
        }
    }
}
