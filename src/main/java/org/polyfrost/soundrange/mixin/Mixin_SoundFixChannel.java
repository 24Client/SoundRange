package org.polyfrost.soundrange.mixin;

import io.github.moehreag.soundfix.b3d_audio.Channel;
import org.polyfrost.soundrange.client.SoundRangeChannel;
import org.polyfrost.soundrange.client.SoundRangeOpenAL;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Channel.class, remap = false)
public abstract class Mixin_SoundFixChannel implements SoundRangeChannel {
    @Shadow
    @Final
    private int source;

    @Unique
    private int soundrange$filterId = 0;

    @Unique
    private int soundrange$sendFilterId = 0;

    @Override
    public int soundrange$getSource() {
        return this.source;
    }

    @Override
    public int soundrange$getFilterId() {
        return this.soundrange$filterId;
    }

    @Override
    public void soundrange$setFilterId(int filterId) {
        this.soundrange$filterId = filterId;
    }

    @Override
    public int soundrange$getSendFilterId() {
        return this.soundrange$sendFilterId;
    }

    @Override
    public void soundrange$setSendFilterId(int sendFilterId) {
        this.soundrange$sendFilterId = sendFilterId;
    }

    @Override
    public void soundrange$cleanupFilter() {
        SoundRangeOpenAL.cleanupChannelFilter(this);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void soundrange$onDestroy(CallbackInfo ci) {
        this.soundrange$cleanupFilter();
    }
}
