package org.polyfrost.soundrange.mixin;

import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.particle.ParticleType;
import net.minecraft.network.packet.s2c.play.AddEntityS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityEventS2CPacket;
import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import net.minecraft.network.packet.s2c.play.ParticleS2CPacket;
import net.minecraft.network.packet.s2c.play.SoundEventS2CPacket;
import org.polyfrost.soundrange.client.DistantExplosionTracker;
import org.polyfrost.soundrange.client.RemoteActionTracker;
import org.polyfrost.soundrange.client.RemoteFootstepTracker;
import org.polyfrost.soundrange.client.SoundRangeEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class Mixin_ClientPlayNetworkHandler {
    @Shadow
    private ClientWorld world;

    @Inject(method = "handleSoundEvent", at = @At("TAIL"))
    private void soundrange$onSoundEvent(SoundEventS2CPacket packet, CallbackInfo ci) {
        String id = SoundRangeEngine.normalizeSoundId(packet.getSound());
        long now = System.currentTimeMillis();
        if (id.startsWith("step.")) {
            RemoteFootstepTracker.recordServerFootstep(packet.getX(), packet.getY(), packet.getZ(), now);
        } else if ("random.explode".equals(id)) {
            DistantExplosionTracker.recordExplosionSound(packet.getX(), packet.getY(), packet.getZ(), now);
        } else {
            RemoteActionTracker.recordServerSound(id, packet.getX(), packet.getY(), packet.getZ(), now);
        }
    }

    @Inject(method = "handleExplosion", at = @At("TAIL"))
    private void soundrange$onExplosion(ExplosionS2CPacket packet, CallbackInfo ci) {
        DistantExplosionTracker.recordExplosionSound(packet.getX(), packet.getY(), packet.getZ(), System.currentTimeMillis());
    }

    @Inject(method = "handleParticle", at = @At("TAIL"))
    private void soundrange$onParticle(ParticleS2CPacket packet, CallbackInfo ci) {
        ParticleType type = packet.getType();
        if (type == ParticleType.EXPLOSION_HUGE || type == ParticleType.EXPLOSION_LARGE) {
            DistantExplosionTracker.onPotentialDistantExplosion(packet.getX(), packet.getY(), packet.getZ());
        }
    }

    @Inject(method = "handleEntityEvent", at = @At("TAIL"))
    private void soundrange$onEntityEvent(EntityEventS2CPacket packet, CallbackInfo ci) {
        if (packet.getEvent() == 2 && this.world != null) {
            RemoteActionTracker.onEntityHurtEvent(this.world, packet.getEntity(this.world));
        }
    }

    @Inject(method = "handleAddEntity", at = @At("TAIL"))
    private void soundrange$onAddEntity(AddEntityS2CPacket packet, CallbackInfo ci) {
        RemoteActionTracker.onAddEntityPacket(packet.getType(), packet.getX(), packet.getY(), packet.getZ());
    }
}
