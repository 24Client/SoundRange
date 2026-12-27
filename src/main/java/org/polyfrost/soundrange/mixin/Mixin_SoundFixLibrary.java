package org.polyfrost.soundrange.mixin;

import io.github.moehreag.soundfix.b3d_audio.Library;
import org.polyfrost.soundrange.client.RaceOutputBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.IntBuffer;

@Mixin(value = Library.class, remap = false)
public abstract class Mixin_SoundFixLibrary {
    @Inject(method = "openDeviceOrFallback", at = @At("HEAD"), cancellable = true)
    private static void soundrange$openLoopbackForRace(
        String deviceName,
        String fallbackDeviceName,
        CallbackInfoReturnable<Long> cir
    ) {
        long loopbackDevice = RaceOutputBridge.tryOpenLoopbackSession(deviceName, fallbackDeviceName);
        if (loopbackDevice != 0L) {
            cir.setReturnValue(loopbackDevice);
        }
    }

    @Redirect(
        method = "init",
        at = @At(
            value = "INVOKE",
            target = "Lorg/lwjgl/openal/ALC10;alcCreateContext(JLjava/nio/IntBuffer;)J"
        )
    )
    private long soundrange$createContextWithLoopbackFormat(long device, IntBuffer attrList) {
        return RaceOutputBridge.createLoopbackContext(device, attrList);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void soundrange$onInitComplete(CallbackInfo ci) {
        RaceOutputBridge.startPumpIfActive();
    }

    @Inject(method = "queryDeviceName", at = @At("HEAD"), cancellable = true)
    private static void soundrange$queryRealDeviceName(long device, CallbackInfoReturnable<String> cir) {
        if (RaceOutputBridge.isLoopbackDevice(device)) {
            cir.setReturnValue(RaceOutputBridge.getHardwareDeviceName());
        }
    }

    @Inject(method = "isCurrentDeviceDisconnected", at = @At("HEAD"), cancellable = true)
    private void soundrange$checkRealHardwareDisconnect(CallbackInfoReturnable<Boolean> cir) {
        if (RaceOutputBridge.isActive()) {
            cir.setReturnValue(RaceOutputBridge.isHardwareDeviceDisconnected());
        }
    }

    @Inject(method = "cleanup", at = @At("HEAD"))
    private void soundrange$stopRaceBeforeCleanup(CallbackInfo ci) {
        RaceOutputBridge.stop();
    }
}
