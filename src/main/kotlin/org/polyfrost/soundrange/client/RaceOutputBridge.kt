package org.polyfrost.soundrange.client

import org.apache.logging.log4j.LogManager
import org.lwjgl.BufferUtils
import org.lwjgl.openal.AL10
import org.lwjgl.openal.ALC
import org.lwjgl.openal.ALC10
import org.lwjgl.openal.ALC11
import org.lwjgl.openal.EXTThreadLocalContext
import org.lwjgl.openal.SOFTHRTF
import org.lwjgl.openal.SOFTLoopback
import org.lwjgl.system.MemoryStack
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Bridges SoundFix's OpenAL Soft HRTF mix through a real-time RACE crosstalk cancellation post-processor.
 *
 * When [AudioOutputMode.BINAURAL_SPEAKERS] is active:
 * 1. SoundFix renders its entire 3D HRTF + EFX (LPF, outdoor reverb, occlusion, projectiles) mix onto
 *    an OpenAL Soft loopback device (`ALC_SOFT_loopback`, stereo float32, `ALC_HRTF_SOFT = TRUE`).
 * 2. A dedicated high-priority daemon thread pulls 256-frame blocks via `alcRenderSamplesSOFT`,
 *    applies [RaceCrosstalkFilter] in-place with zero allocations, and streams the resulting stereo PCM
 *    to the real hardware OpenAL device (`ALC_HRTF_SOFT = FALSE`) on its own thread-local context
 *    (`ALC_EXT_thread_local_context`).
 */
object RaceOutputBridge {
    private val LOGGER = LogManager.getLogger("SoundRange/RACE")

    private const val BLOCK_FRAMES = 256
    private const val NUM_BUFFERS = 4
    private const val DEFAULT_SAMPLE_RATE = 48000
    private const val ALC_CONNECTED = 0x313
    private const val ALC_OUTPUT_LIMITER_SOFT = 0x199A
    private const val PUMP_PARK_NANOS = 2_000_000L

    @Volatile
    private var loopbackDeviceHandle = 0L

    @Volatile
    private var hardwareDeviceHandle = 0L

    @Volatile
    private var hardwareContextHandle = 0L

    @Volatile
    private var hardwareDeviceName = "(None)"

    @Volatile
    private var hardwareSupportsDisconnect = false

    @Volatile
    private var activeSampleRate = DEFAULT_SAMPLE_RATE

    @Volatile
    private var bridgeReady = false

    @Volatile
    private var lastFailureReason: String? = null

    private val running = AtomicBoolean(false)
    private val clearFilterRequested = AtomicBoolean(false)

    @Volatile
    private var pumpThread: Thread? = null

    /** Live zero-reload A/B bypass used by the calibration screen. */
    @Volatile
    private var calibrationBypass = false

    /**
     * Pure single-channel isolation pulse injected directly before RACE for ear-null calibration
     * (0 = off, 1 = pure Left L_in only, 2 = pure Right R_in only).
     */
    @Volatile
    private var isolationPulseChannel = 0

    @JvmStatic
    fun isCalibrationBypass(): Boolean = calibrationBypass

    @JvmStatic
    fun setCalibrationBypass(bypass: Boolean) {
        if (calibrationBypass != bypass) {
            calibrationBypass = bypass
            clearFilterRequested.set(true)
        }
    }

    @JvmStatic
    fun getIsolationPulseChannel(): Int = isolationPulseChannel

    @JvmStatic
    fun setIsolationPulseChannel(channel: Int) {
        isolationPulseChannel = channel.coerceIn(0, 2)
    }

    @JvmStatic
    fun clearCalibrationOverrides() {
        isolationPulseChannel = 0
        if (calibrationBypass) {
            calibrationBypass = false
            clearFilterRequested.set(true)
        }
    }

    @JvmStatic
    fun isActive(): Boolean = loopbackDeviceHandle != 0L

    @JvmStatic
    fun isPumpRunning(): Boolean = running.get() && bridgeReady

    @JvmStatic
    fun isLoopbackDevice(device: Long): Boolean = device != 0L && device == loopbackDeviceHandle

    @JvmStatic
    fun getLastFailureReason(): String? = lastFailureReason

    @JvmStatic
    fun getHardwareDeviceName(): String = hardwareDeviceName

    @JvmStatic
    fun isHardwareDeviceDisconnected(): Boolean {
        val hw = hardwareDeviceHandle
        if (hw == 0L || !hardwareSupportsDisconnect) return false
        return ALC11.alcGetInteger(hw, ALC_CONNECTED) == 0
    }

    @JvmStatic
    fun requestFilterReset() {
        clearFilterRequested.set(true)
    }

    /**
     * Called from `Mixin_SoundFixLibrary` inside `openDeviceOrFallback`.
     * Returns the OpenAL Soft loopback device handle if RACE mode is active and supported,
     * or `0L` to let SoundFix open a normal hardware device.
     */
    @JvmStatic
    fun tryOpenLoopbackSession(requestedDevice: String?, fallbackDevice: String?): Long {
        stop()
        lastFailureReason = null

        if (!SoundRangeConfig.enabled || !SoundRangeConfig.currentOutputMode().usesRaceXtc) {
            return 0L
        }

        var hwDevice = 0L
        var hwContext = 0L
        var lbDevice = 0L
        try {
            hwDevice = openHardwareDevice(requestedDevice, fallbackDevice)
            if (hwDevice == 0L) {
                lastFailureReason = "Could not open audio output device"
                LOGGER.warn("RACE bridge skipped: {}", lastFailureReason)
                return 0L
            }

            val hwCaps = ALC.createCapabilities(hwDevice)
            if (!hwCaps.ALC_SOFT_loopback || !hwCaps.ALC_EXT_thread_local_context) {
                lastFailureReason = "OpenAL driver does not support loopback/thread-local context"
                LOGGER.warn("RACE bridge unavailable: {}", lastFailureReason)
                ALC10.alcCloseDevice(hwDevice)
                return 0L
            }

            val queriedName = queryHardwareName(hwDevice)
            val supportsDisconnect = ALC10.alcIsExtensionPresent(hwDevice, "ALC_EXT_disconnect")
            val hwRate = ALC10.alcGetInteger(hwDevice, ALC10.ALC_FREQUENCY)
                .takeIf { it in 22050..192000 } ?: DEFAULT_SAMPLE_RATE

            // Create pure stereo hardware context (explicitly disable HRTF on output to prevent double-HRTF)
            hwContext = MemoryStack.stackPush().use { stack ->
                val attrs = stack.callocInt(5)
                if (hwCaps.ALC_SOFT_HRTF) {
                    attrs.put(SOFTHRTF.ALC_HRTF_SOFT).put(ALC10.ALC_FALSE)
                }
                attrs.put(0).flip()
                ALC10.alcCreateContext(hwDevice, attrs)
            }
            if (hwContext == 0L) {
                lastFailureReason = "Failed to create hardware stereo OpenAL context"
                LOGGER.warn("RACE bridge failed: {}", lastFailureReason)
                ALC10.alcCloseDevice(hwDevice)
                return 0L
            }

            lbDevice = SOFTLoopback.alcLoopbackOpenDeviceSOFT(null as CharSequence?)
            if (lbDevice == 0L) {
                lastFailureReason = "Failed to open OpenAL Soft loopback device"
                LOGGER.warn("RACE bridge failed: {}", lastFailureReason)
                ALC10.alcDestroyContext(hwContext)
                ALC10.alcCloseDevice(hwDevice)
                return 0L
            }

            val chosenRate = chooseRenderRate(lbDevice, hwRate)
            if (chosenRate <= 0) {
                lastFailureReason = "Loopback device does not support stereo float32 rendering"
                LOGGER.warn("RACE bridge failed: {}", lastFailureReason)
                ALC10.alcCloseDevice(lbDevice)
                ALC10.alcDestroyContext(hwContext)
                ALC10.alcCloseDevice(hwDevice)
                return 0L
            }

            hardwareDeviceHandle = hwDevice
            hardwareContextHandle = hwContext
            hardwareDeviceName = queriedName
            hardwareSupportsDisconnect = supportsDisconnect
            loopbackDeviceHandle = lbDevice
            activeSampleRate = chosenRate
            bridgeReady = false
            return lbDevice
        } catch (t: Throwable) {
            lastFailureReason = t.message ?: t.javaClass.simpleName
            LOGGER.warn("Failed to initialize RACE OpenAL loopback session; falling back to normal audio", t)
            if (lbDevice != 0L) runCatching { ALC10.alcCloseDevice(lbDevice) }
            if (hwContext != 0L) runCatching { ALC10.alcDestroyContext(hwContext) }
            if (hwDevice != 0L) runCatching { ALC10.alcCloseDevice(hwDevice) }
            return 0L
        }
    }

    /**
     * Called from `Mixin_SoundFixLibrary` redirecting `ALC10.alcCreateContext` when targeting our loopback device.
     */
    @JvmStatic
    fun createLoopbackContext(device: Long, fallbackAttrs: IntBuffer?): Long {
        if (!isLoopbackDevice(device)) {
            return ALC10.alcCreateContext(device, fallbackAttrs)
        }
        return MemoryStack.stackPush().use { stack ->
            val attrs = stack.callocInt(17)
            attrs.put(SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT).put(SOFTLoopback.ALC_STEREO_SOFT)
            attrs.put(SOFTLoopback.ALC_FORMAT_TYPE_SOFT).put(SOFTLoopback.ALC_FLOAT_SOFT)
            attrs.put(ALC10.ALC_FREQUENCY).put(activeSampleRate)
            val hrtfCount = ALC10.alcGetInteger(device, SOFTHRTF.ALC_NUM_HRTF_SPECIFIERS_SOFT)
            if (hrtfCount > 0) {
                attrs.put(SOFTHRTF.ALC_HRTF_SOFT).put(ALC10.ALC_TRUE)
                attrs.put(SOFTHRTF.ALC_HRTF_ID_SOFT).put(0)
            }
            attrs.put(ALC_OUTPUT_LIMITER_SOFT).put(ALC10.ALC_TRUE)
            attrs.put(ALC11.ALC_MONO_SOURCES).put(255)
            attrs.put(0).flip()
            ALC10.alcCreateContext(device, attrs)
        }
    }

    /**
     * Called at the end of `Library.init` once `loopbackContext` is active and `AL` capabilities are created.
     */
    @JvmStatic
    fun startPumpIfActive() {
        val lb = loopbackDeviceHandle
        val hwCtx = hardwareContextHandle
        val rate = activeSampleRate
        if (lb == 0L || hwCtx == 0L) return
        if (!running.compareAndSet(false, true)) return

        clearFilterRequested.set(true)
        val thread = Thread(
            { runPumpLoop(lb, hwCtx, rate) },
            "SoundRange-RACE-Audio",
        ).apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
        pumpThread = thread
        thread.start()
        LOGGER.info(
            "RACE Binaural Speakers bridge active ({} Hz, {} frame blocks -> {})",
            rate,
            BLOCK_FRAMES,
            hardwareDeviceName,
        )
    }

    /**
     * Stops the pump thread and releases the hardware stereo device/context.
     * Must be called before `Library.cleanup` destroys the loopback context/device.
     */
    @JvmStatic
    fun stop() {
        running.set(false)
        clearCalibrationOverrides()
        val thread = pumpThread
        pumpThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            LockSupport.unpark(thread)
            try {
                thread.join(750L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        val hwCtx = hardwareContextHandle
        val hwDev = hardwareDeviceHandle
        hardwareContextHandle = 0L
        hardwareDeviceHandle = 0L
        loopbackDeviceHandle = 0L
        hardwareDeviceName = "(None)"
        hardwareSupportsDisconnect = false
        bridgeReady = false

        if (hwCtx != 0L) {
            runCatching { ALC10.alcDestroyContext(hwCtx) }
        }
        if (hwDev != 0L) {
            runCatching { ALC10.alcCloseDevice(hwDev) }
        }
    }

    private fun runPumpLoop(loopbackDevice: Long, hwContext: Long, sampleRate: Int) {
        var source = 0
        var buffers: IntArray? = null

        try {
            if (!EXTThreadLocalContext.alcSetThreadContext(hwContext)) {
                lastFailureReason = "Could not bind hardware stereo OpenAL thread context"
                LOGGER.warn("RACE audio pump aborted: {}", lastFailureReason)
                running.set(false)
                return
            }

            AL10.alGetError()
            source = AL10.alGenSources()
            val bufIds = IntArray(NUM_BUFFERS) { AL10.alGenBuffers() }
            buffers = bufIds

            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE)
            AL10.alSource3f(source, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f)
            AL10.alSourcef(source, AL10.AL_GAIN, 1.0f)
            AL10.alSourcef(source, AL10.AL_PITCH, 1.0f)
            AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0.0f)

            val filter = RaceCrosstalkFilter(sampleRate)
            filter.setParameters(
                SoundRangeConfig.raceDelayMicros.toDouble(),
                SoundRangeConfig.raceStrength.toDouble(),
                immediate = true,
            )

            // Pre-allocate all working buffers ONCE so the steady-state loop performs zero allocations
            val floatBuf = FloatArray(BLOCK_FRAMES * 2)
            val pcmBytes = BufferUtils.createByteBuffer(BLOCK_FRAMES * 4)
            val pcmShorts = pcmBytes.asShortBuffer()
            val unqueued = IntArray(1)
            val isolationPulse = BinauralTestSound.synthesizeCalibrationPulseFloat(sampleRate)
            val isolationCursor = IntArray(1)

            // Prime queue with initial blocks and start playback
            for (i in 0 until NUM_BUFFERS) {
                renderProcessAndUpload(
                    loopbackDevice,
                    filter,
                    floatBuf,
                    pcmBytes,
                    pcmShorts,
                    bufIds[i],
                    sampleRate,
                    isolationPulse,
                    isolationCursor,
                )
            }
            AL10.alSourceQueueBuffers(source, bufIds)
            AL10.alSourcePlay(source)
            bridgeReady = true

            while (running.get()) {
                if (clearFilterRequested.getAndSet(false)) {
                    filter.reset()
                }

                val processed = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED)
                if (processed > 0) {
                    var count = processed
                    while (count > 0 && running.get()) {
                        AL10.alSourceUnqueueBuffers(source, unqueued)
                        val bufId = unqueued[0]
                        renderProcessAndUpload(
                            loopbackDevice,
                            filter,
                            floatBuf,
                            pcmBytes,
                            pcmShorts,
                            bufId,
                            sampleRate,
                            isolationPulse,
                            isolationCursor,
                        )
                        AL10.alSourceQueueBuffers(source, bufId)
                        count--
                    }
                    if (running.get() && AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
                        AL10.alSourcePlay(source)
                    }
                } else {
                    LockSupport.parkNanos(PUMP_PARK_NANOS)
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                lastFailureReason = t.message ?: t.javaClass.simpleName
                LOGGER.warn("RACE audio pump stopped unexpectedly", t)
            }
        } finally {
            bridgeReady = false
            runCatching {
                if (source != 0) {
                    AL10.alSourceStop(source)
                    AL10.alSourcei(source, AL10.AL_BUFFER, 0)
                    AL10.alDeleteSources(source)
                }
                if (buffers != null) {
                    AL10.alDeleteBuffers(buffers)
                }
            }
            runCatching { EXTThreadLocalContext.alcSetThreadContext(0L) }
        }
    }

    private fun renderProcessAndUpload(
        loopbackDevice: Long,
        filter: RaceCrosstalkFilter,
        floatBuf: FloatArray,
        pcmBytes: ByteBuffer,
        pcmShorts: ShortBuffer,
        bufferId: Int,
        sampleRate: Int,
        isolationPulse: FloatArray,
        isolationCursor: IntArray,
    ) {
        SOFTLoopback.alcRenderSamplesSOFT(loopbackDevice, floatBuf, BLOCK_FRAMES)

        val isoChannel = isolationPulseChannel
        if (isoChannel != 0 && isolationPulse.isNotEmpty()) {
            var pos = isolationCursor[0]
            val len = isolationPulse.size
            var frame = 0
            while (frame < BLOCK_FRAMES) {
                val sample = isolationPulse[pos] * 0.55f
                pos++
                if (pos >= len) pos = 0
                val base = frame * 2
                if (isoChannel == 1) {
                    floatBuf[base] = sample
                    floatBuf[base + 1] = 0.0f
                } else {
                    floatBuf[base] = 0.0f
                    floatBuf[base + 1] = sample
                }
                frame++
            }
            isolationCursor[0] = pos
        }

        if (!calibrationBypass) {
            filter.setParameters(
                SoundRangeConfig.raceDelayMicros.toDouble(),
                SoundRangeConfig.raceStrength.toDouble(),
                immediate = false,
            )
            filter.processStereoInterleaved(floatBuf, BLOCK_FRAMES)
        }

        val totalSamples = BLOCK_FRAMES * 2
        pcmShorts.clear()
        var i = 0
        while (i < totalSamples) {
            val s = (floatBuf[i] * 32767.0f).toInt().coerceIn(-32768, 32767)
            pcmShorts.put(s.toShort())
            i++
        }
        pcmBytes.position(0)
        pcmBytes.limit(totalSamples * 2)
        AL10.alBufferData(bufferId, AL10.AL_FORMAT_STEREO16, pcmBytes, sampleRate)
    }

    private fun openHardwareDevice(requested: String?, fallback: String?): Long {
        if (!requested.isNullOrEmpty()) {
            val d = tryOpen(requested)
            if (d != 0L) return d
        }
        if (!fallback.isNullOrEmpty()) {
            val d = tryOpen(fallback)
            if (d != 0L) return d
        }
        return tryOpen(null)
    }

    private fun tryOpen(name: String?): Long {
        val device = ALC10.alcOpenDevice(name)
        if (device == 0L) return 0L
        if (ALC10.alcGetError(device) != ALC10.ALC_NO_ERROR) {
            ALC10.alcCloseDevice(device)
            return 0L
        }
        return device
    }

    private fun queryHardwareName(device: Long): String {
        val allSpec = ALC10.alcGetString(device, ALC11.ALC_ALL_DEVICES_SPECIFIER)
        if (!allSpec.isNullOrBlank()) return allSpec
        val spec = ALC10.alcGetString(device, ALC10.ALC_DEVICE_SPECIFIER)
        if (!spec.isNullOrBlank()) return spec
        return "Default Speakers"
    }

    private fun chooseRenderRate(loopbackDevice: Long, preferredRate: Int): Int {
        if (SOFTLoopback.alcIsRenderFormatSupportedSOFT(
                loopbackDevice,
                preferredRate,
                SOFTLoopback.ALC_STEREO_SOFT,
                SOFTLoopback.ALC_FLOAT_SOFT,
            )
        ) {
            return preferredRate
        }
        if (preferredRate != 48000 && SOFTLoopback.alcIsRenderFormatSupportedSOFT(
                loopbackDevice,
                48000,
                SOFTLoopback.ALC_STEREO_SOFT,
                SOFTLoopback.ALC_FLOAT_SOFT,
            )
        ) {
            return 48000
        }
        if (preferredRate != 44100 && SOFTLoopback.alcIsRenderFormatSupportedSOFT(
                loopbackDevice,
                44100,
                SOFTLoopback.ALC_STEREO_SOFT,
                SOFTLoopback.ALC_FLOAT_SOFT,
            )
        ) {
            return 44100
        }
        return 0
    }
}
