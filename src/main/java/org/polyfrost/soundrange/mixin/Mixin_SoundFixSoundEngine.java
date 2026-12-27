package org.polyfrost.soundrange.mixin;

import io.github.moehreag.soundfix.b3d_audio.Listener;
import io.github.moehreag.soundfix.b3d_audio.ListenerTransform;
import io.github.moehreag.soundfix.sounds.ChannelAccess;
import io.github.moehreag.soundfix.sounds.SoundEngine;
import io.github.moehreag.soundfix.sounds.SoundEngineExecutor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.options.GameOptions;
import net.minecraft.client.sound.Sound;
import net.minecraft.client.sound.SoundCategory;
import net.minecraft.client.sound.instance.SoundInstance;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;
import org.polyfrost.soundrange.client.AcousticParams;
import org.polyfrost.soundrange.client.AcousticResult;
import org.polyfrost.soundrange.client.BinauralTestSound;
import org.polyfrost.soundrange.client.ProjectileAudioManager;
import org.polyfrost.soundrange.client.RaceOutputBridge;
import org.polyfrost.soundrange.client.SoundFixCompat;
import org.polyfrost.soundrange.client.SoundOcclusion;
import org.polyfrost.soundrange.client.SoundProfile;
import org.polyfrost.soundrange.client.SoundRangeConfig;
import org.polyfrost.soundrange.client.SoundRangeEngine;
import org.polyfrost.soundrange.client.SoundRangeOpenAL;
import org.polyfrost.soundrange.client.SoundTier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;

@Mixin(value = SoundEngine.class, remap = false)
public abstract class Mixin_SoundFixSoundEngine {
    @Shadow
    @Final
    private Listener listener;

    @Shadow
    @Final
    private GameOptions options;

    @Shadow
    private boolean loaded;

    @Shadow
    @Final
    private SoundEngineExecutor executor;

    @Shadow
    @Final
    private Map<SoundInstance, ChannelAccess.ChannelHandle> instanceToChannel;

    @Shadow
    @Final
    private Map<SoundInstance, Sound> instanceToSound;

    @Shadow
    protected abstract float calculateVolume(SoundInstance soundInstance, Sound sound);

    @Unique
    private final Map<SoundInstance, SoundProfile> soundrange$activeProfiles = new WeakHashMap<>();

    @Inject(method = "loadLibrary", at = @At("HEAD"))
    private void soundrange$onPreLoadLibrary(CallbackInfo ci) {
        SoundFixCompat.onSoundEnginePreInit();
        SoundRangeOpenAL.resetCapabilities();
        ProjectileAudioManager.onContextReset();
        BinauralTestSound.onContextReset();
    }

    @Inject(method = "loadLibrary", at = @At("TAIL"))
    private void soundrange$onPostLoadLibrary(CallbackInfo ci) {
        BinauralTestSound.bindExecutor(this.executor);
    }

    @Inject(method = "reload", at = @At("HEAD"))
    private void soundrange$onReload(CallbackInfo ci) {
        this.soundrange$activeProfiles.clear();
        SoundRangeOpenAL.resetCapabilities();
        ProjectileAudioManager.onContextReset();
        BinauralTestSound.onContextReset();
        RaceOutputBridge.requestFilterReset();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void soundrange$onDestroy(CallbackInfo ci) {
        this.soundrange$activeProfiles.clear();
        SoundRangeOpenAL.resetCapabilities();
        ProjectileAudioManager.onContextReset();
        BinauralTestSound.onContextReset();
        BinauralTestSound.bindExecutor(null);
        RaceOutputBridge.requestFilterReset();
    }

    @Inject(method = "pause", at = @At("HEAD"))
    private void soundrange$onPause(CallbackInfo ci) {
        ProjectileAudioManager.onPausedOrStopped(this.executor);
        RaceOutputBridge.requestFilterReset();
    }

    @Inject(method = "stopAll", at = @At("HEAD"))
    private void soundrange$onStopAll(CallbackInfo ci) {
        ProjectileAudioManager.onPausedOrStopped(this.executor);
        RaceOutputBridge.requestFilterReset();
    }

    @Inject(method = "updateSource", at = @At("TAIL"))
    private void soundrange$onUpdateSource(ListenerTransform transform, CallbackInfo ci) {
        if (this.loaded && transform != null) {
            ProjectileAudioManager.onFrameUpdate(transform.position(), this.executor);
        }
    }

    @Inject(
        method = "play",
        at = @At(
            value = "INVOKE",
            target = "Lio/github/moehreag/soundfix/sounds/ChannelAccess$ChannelHandle;execute(Ljava/util/function/Consumer;)V",
            shift = At.Shift.AFTER,
            ordinal = 0
        )
    )
    private void soundrange$onAfterChannelConfig(SoundInstance soundInstance, CallbackInfo ci) {
        if (!SoundRangeConfig.getEnabled()) {
            return;
        }
        if (soundInstance == null || soundInstance.getAttenuationType() != SoundInstance.Attenuation.LINEAR) {
            return;
        }

        SoundProfile profile = SoundRangeEngine.classify(soundInstance.getLocation().toString());
        if (profile.getTier() == SoundTier.EXEMPT) {
            return;
        }

        ChannelAccess.ChannelHandle handle = this.instanceToChannel.get(soundInstance);
        Sound soundEntry = this.instanceToSound.get(soundInstance);
        if (handle == null || soundEntry == null) {
            return;
        }

        float baseVolume = this.calculateVolume(soundInstance, soundEntry);
        AcousticParams params = SoundRangeConfig.snapshot();
        AcousticResult result = this.soundrange$evaluate(soundInstance, profile, baseVolume, params);
        if (!result.getManaged()) {
            return;
        }

        final float gain = result.getAudible() ? result.getGain() : 0.0f;
        final float gainHF = result.getGainHF();
        final float reverbSend = result.getReverbSend();
        handle.execute(channel -> SoundRangeOpenAL.applyToChannel(channel, gain, gainHF, reverbSend));
        this.soundrange$activeProfiles.put(soundInstance, profile);
    }

    @Inject(method = "tickNonPaused", at = @At("TAIL"))
    private void soundrange$onTickNonPaused(CallbackInfo ci) {
        if (this.loaded) {
            float playerCatVol = this.options != null ? this.options.getSoundCategoryVolume(SoundCategory.PLAYERS) : 1.0f;
            ProjectileAudioManager.onClientTick(this.listener.getTransform().position(), playerCatVol, this.executor);
        }

        if (this.soundrange$activeProfiles.isEmpty()) {
            return;
        }
        if (!SoundRangeConfig.getEnabled()) {
            this.soundrange$activeProfiles.clear();
            return;
        }

        AcousticParams params = SoundRangeConfig.snapshot();
        Iterator<Map.Entry<SoundInstance, SoundProfile>> it = this.soundrange$activeProfiles.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<SoundInstance, SoundProfile> entry = it.next();
            SoundInstance soundInstance = entry.getKey();
            ChannelAccess.ChannelHandle handle = this.instanceToChannel.get(soundInstance);
            Sound soundEntry = this.instanceToSound.get(soundInstance);
            if (handle == null || soundEntry == null) {
                it.remove();
                continue;
            }

            float baseVolume = this.calculateVolume(soundInstance, soundEntry);
            AcousticResult result = this.soundrange$evaluate(soundInstance, entry.getValue(), baseVolume, params);
            if (!result.getManaged()) {
                continue;
            }

            final float gain = result.getAudible() ? result.getGain() : 0.0f;
            final float gainHF = result.getGainHF();
            final float reverbSend = result.getReverbSend();
            handle.execute(channel -> SoundRangeOpenAL.applyToChannel(channel, gain, gainHF, reverbSend));
        }
    }

    @Unique
    private AcousticResult soundrange$evaluate(
        SoundInstance soundInstance,
        SoundProfile profile,
        float baseVolume,
        AcousticParams params
    ) {
        Vec3d listenerPos = this.listener.getTransform().position();
        double sx = soundInstance.getX();
        double sy = soundInstance.getY();
        double sz = soundInstance.getZ();

        double dx = sx - listenerPos.x;
        double dy = sy - listenerPos.y;
        double dz = sz - listenerPos.z;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);

        double horizDistToPlayer = distance;
        Minecraft mc = Minecraft.getInstance();
        PlayerEntity player = mc != null ? mc.player : null;
        if (player != null) {
            double pdx = sx - player.x;
            double pdz = sz - player.z;
            horizDistToPlayer = Math.sqrt(pdx * pdx + pdz * pdz);
        }

        double occlusion = SoundOcclusion.measureOcclusion(
            listenerPos.x,
            listenerPos.y,
            listenerPos.z,
            sx,
            sy,
            sz,
            profile.getTier() == SoundTier.FOOTSTEPS
        );

        return SoundRangeEngine.computeAcoustics(profile, distance, horizDistToPlayer, baseVolume, params, occlusion);
    }
}
