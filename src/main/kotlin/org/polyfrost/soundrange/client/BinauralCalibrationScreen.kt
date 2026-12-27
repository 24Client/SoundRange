package org.polyfrost.soundrange.client

import net.minecraft.client.gui.GuiElement
import net.minecraft.client.gui.screen.Screen
import org.lwjgl.input.Keyboard
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private data class DeskPreset(
    val label: String,
    val delayMicros: Float,
    val strength: Float,
)

/**
 * Interactive setup guide for tuning RACE crosstalk cancellation delay and strength:
 * - 4 one-click desk spacing presets (Soundbar, Compact, Standard, Wide)
 * - Ear-Null pure single-channel isolation pulse (objective loudness minimum at opposite ear)
 * - 360-degree orbiting HRTF + RACE test with top-down radar indicator
 * - Instant zero-reload XTC ON / OFF A/B compare toggle
 */
class BinauralCalibrationScreen(
    private val parentScreen: Screen?,
) : Screen() {
    companion object {
        private const val PANEL_WIDTH = 396
        private const val PADDING = 14
        private const val SLIDER_HEIGHT = 20
        private const val BUTTON_HEIGHT = 18
        private const val RADAR_SIZE = 44
        private const val ORBIT_PERIOD_SECONDS = 6.0

        private const val COLOR_BACKDROP = 0xB8080A10.toInt()
        private const val COLOR_PANEL = 0xF2151923.toInt()
        private const val COLOR_BORDER = 0xFF333D52.toInt()
        private const val COLOR_TRACK = 0xFF232A3A.toInt()
        private const val COLOR_TRACK_FILL = 0xFF3F7EE8.toInt()
        private const val COLOR_HANDLE = 0xFFF2F6FF.toInt()
        private const val COLOR_BTN = 0xFF232B3D.toInt()
        private const val COLOR_BTN_HOVER = 0xFF313D57.toInt()
        private const val COLOR_BTN_ACTIVE = 0xFF226845.toInt()
        private const val COLOR_BTN_ACTIVE_HOVER = 0xFF2B8257.toInt()
        private const val COLOR_BTN_WARN = 0xFF7D4B1D.toInt()
        private const val COLOR_BTN_WARN_HOVER = 0xFF965B24.toInt()
        private const val COLOR_BTN_SELECTED = 0xFF2D4C82.toInt()
        private const val COLOR_TEXT = 0xFFF2F5FA.toInt()
        private const val COLOR_MUTED = 0xFFB0B9CC.toInt()
        private const val COLOR_STATUS_OK = 0xFF63D992.toInt()
        private const val COLOR_STATUS_WARN = 0xFFF2BC57.toInt()
        private const val COLOR_STATUS_ERR = 0xFFFF6B6B.toInt()
        private const val COLOR_RADAR_BG = 0xFF10141D.toInt()
        private const val COLOR_RADAR_DOT = 0xFF63D992.toInt()
        private const val COLOR_RADAR_HEAD = 0xFF8FA3C7.toInt()

        private const val DRAG_NONE = 0
        private const val DRAG_DELAY = 1
        private const val DRAG_STRENGTH = 2

        private const val MODE_EAR_NULL_LEFT = 0
        private const val MODE_EAR_NULL_RIGHT = 1
        private const val MODE_ORBIT_360 = 2

        private val PRESETS = listOf(
            DeskPreset("Soundbar", 95f, 0.70f),
            DeskPreset("Compact", 185f, 0.65f),
            DeskPreset("Standard", 260f, 0.60f),
            DeskPreset("Wide", 330f, 0.55f),
        )
    }

    private var draggingControl = DRAG_NONE
    private var testMode = MODE_EAR_NULL_LEFT
    private var dirty = false
    private var orbitStartNs = System.nanoTime()
    private var currentOrbitAngleRad = -PI.toFloat() / 2.0f

    private var panelX = 0
    private var panelY = 0
    private var panelHeight = 290
    private var innerX = 0
    private var innerWidth = 0
    private var textColumnWidth = 0

    private var presetsY = 0
    private var presetBtnW = 0
    private var testModeY = 0
    private var modeBtnW = 0
    private var delaySliderY = 0
    private var strengthSliderY = 0
    private var actionRowY = 0
    private var bottomRowY = 0
    private var halfBtnW = 0
    private var rightHalfX = 0
    private var radarX = 0
    private var radarY = 0

    override fun init() {
        super.init()
        innerWidth = PANEL_WIDTH - PADDING * 2
        textColumnWidth = innerWidth - RADAR_SIZE - 12

        val guidanceLines = currentGuidanceSteps().sumOf { textRenderer.split(it, textColumnWidth).size }
        val guidanceHeight = (guidanceLines * 10 + 4).coerceAtLeast(RADAR_SIZE + 8)
        val presetsTop = 40 + guidanceHeight + 6
        panelHeight = presetsTop + 178

        panelX = (width - PANEL_WIDTH) / 2
        panelY = (height - panelHeight) / 2
        innerX = panelX + PADDING
        radarX = innerX + innerWidth - RADAR_SIZE
        radarY = panelY + 42

        presetsY = panelY + presetsTop
        presetBtnW = (innerWidth - 12) / 4

        testModeY = presetsY + 26
        modeBtnW = (innerWidth - 8) / 3

        delaySliderY = testModeY + 28
        strengthSliderY = delaySliderY + 36
        actionRowY = strengthSliderY + 34
        bottomRowY = actionRowY + 24

        halfBtnW = (innerWidth - 6) / 2
        rightHalfX = innerX + halfBtnW + 6
    }

    override fun tick() {
        super.tick()
        if (testMode == MODE_ORBIT_360 && BinauralTestSound.isOrbitPlaying()) {
            val elapsedSec = (System.nanoTime() - orbitStartNs) * 1e-9
            val angle = ((elapsedSec / ORBIT_PERIOD_SECONDS) * 2.0 * PI).toFloat()
            currentOrbitAngleRad = angle
            BinauralTestSound.updateOrbitAngle(angle)
        }
    }

    override fun render(mouseX: Int, mouseY: Int, tickDelta: Float) {
        GuiElement.fill(0, 0, width, height, COLOR_BACKDROP)

        GuiElement.fill(panelX - 1, panelY - 1, panelX + PANEL_WIDTH + 1, panelY + panelHeight + 1, COLOR_BORDER)
        GuiElement.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + panelHeight, COLOR_PANEL)

        drawCenteredString(textRenderer, "Binaural Speakers Calibration", width / 2, panelY + 11, COLOR_TEXT)
        val (statusText, statusColor) = resolveStatus()
        drawCenteredString(textRenderer, statusText, width / 2, panelY + 23, statusColor)

        // Dynamic concise guidance on the left + live head/source radar on the right
        var lineY = panelY + 40
        for (step in currentGuidanceSteps()) {
            for (line in textRenderer.split(step, textColumnWidth)) {
                drawString(textRenderer, line, innerX, lineY, COLOR_MUTED)
                lineY += 10
            }
            lineY += 2
        }
        drawMiniRadar(radarX, radarY, RADAR_SIZE)

        // Row 0: 4 one-click desk presets
        for (i in PRESETS.indices) {
            val preset = PRESETS[i]
            val bx = innerX + i * (presetBtnW + 4)
            val isSelected = abs(SoundRangeConfig.raceDelayMicros - preset.delayMicros) < 2.0f &&
                abs(SoundRangeConfig.raceStrength - preset.strength) < 0.015f
            drawButton(
                x = bx,
                y = presetsY,
                w = presetBtnW,
                label = preset.label,
                mouseX = mouseX,
                mouseY = mouseY,
                style = if (isSelected) ButtonStyle.SELECTED else ButtonStyle.NORMAL,
            )
        }

        // Row 1: Test mode selector (Ear-Null Left | Ear-Null Right | 360 Orbit)
        val modeLabels = listOf("Ear-Null Left", "Ear-Null Right", "360\u00B0 Orbit")
        for (i in modeLabels.indices) {
            val bx = innerX + i * (modeBtnW + 4)
            drawButton(
                x = bx,
                y = testModeY,
                w = modeBtnW,
                label = modeLabels[i],
                mouseX = mouseX,
                mouseY = mouseY,
                style = if (testMode == i) ButtonStyle.SELECTED else ButtonStyle.NORMAL,
            )
        }

        // Delay slider (50 - 400 us)
        val delayUs = SoundRangeConfig.raceDelayMicros.toDouble()
            .coerceIn(RaceCrosstalkFilter.MIN_DELAY_MICROS, RaceCrosstalkFilter.MAX_DELAY_MICROS)
        val delayFrac = (
            (delayUs - RaceCrosstalkFilter.MIN_DELAY_MICROS) /
                (RaceCrosstalkFilter.MAX_DELAY_MICROS - RaceCrosstalkFilter.MIN_DELAY_MICROS)
            ).toFloat()
        drawSlider(
            x = innerX,
            y = delaySliderY,
            w = innerWidth,
            fraction = delayFrac,
            label = "Speaker Delay: ${delayUs.roundToInt()} \u00B5s",
            leftTag = "Close (50 \u00B5s)",
            rightTag = "Wide (400 \u00B5s)",
        )

        // Strength slider (0.30 - 0.85)
        val strength = SoundRangeConfig.raceStrength.toDouble()
            .coerceIn(RaceCrosstalkFilter.MIN_STRENGTH, RaceCrosstalkFilter.MAX_STRENGTH)
        val strengthFrac = (
            (strength - RaceCrosstalkFilter.MIN_STRENGTH) /
                (RaceCrosstalkFilter.MAX_STRENGTH - RaceCrosstalkFilter.MIN_STRENGTH)
            ).toFloat()
        drawSlider(
            x = innerX,
            y = strengthSliderY,
            w = innerWidth,
            fraction = strengthFrac,
            label = String.format(Locale.ROOT, "Cancellation Strength: %.2f", strength),
            leftTag = "Gentle (0.30)",
            rightTag = "Strong (0.85)",
        )

        // Action row: Play/Stop Test + Instant A/B Bypass
        val playing = BinauralTestSound.isAnyTestPlaying()
        drawButton(
            x = innerX,
            y = actionRowY,
            w = halfBtnW,
            label = if (playing) "Stop Test Sound" else "Play Test Sound",
            mouseX = mouseX,
            mouseY = mouseY,
            style = if (playing) ButtonStyle.ACTIVE else ButtonStyle.NORMAL,
        )
        val bypassed = RaceOutputBridge.isCalibrationBypass()
        drawButton(
            x = rightHalfX,
            y = actionRowY,
            w = halfBtnW,
            label = if (bypassed) "A/B Compare: XTC OFF" else "A/B Compare: XTC ON",
            mouseX = mouseX,
            mouseY = mouseY,
            style = if (bypassed) ButtonStyle.WARN else ButtonStyle.ACTIVE,
        )

        // Bottom row: Done (full width or paired with Reset)
        drawButton(
            x = innerX,
            y = bottomRowY,
            w = innerWidth,
            label = "Done",
            mouseX = mouseX,
            mouseY = mouseY,
            style = ButtonStyle.NORMAL,
        )

        super.render(mouseX, mouseY, tickDelta)
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton != 0) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
        }

        // Desk presets
        for (i in PRESETS.indices) {
            val bx = innerX + i * (presetBtnW + 4)
            if (isInside(mouseX, mouseY, bx, presetsY, presetBtnW, BUTTON_HEIGHT)) {
                val preset = PRESETS[i]
                SoundRangeConfig.raceDelayMicros = preset.delayMicros
                SoundRangeConfig.raceStrength = preset.strength
                dirty = true
                return
            }
        }

        // Test mode tabs
        for (i in 0..2) {
            val bx = innerX + i * (modeBtnW + 4)
            if (isInside(mouseX, mouseY, bx, testModeY, modeBtnW, BUTTON_HEIGHT)) {
                testMode = i
                if (BinauralTestSound.isAnyTestPlaying()) {
                    startSelectedTestSound()
                }
                return
            }
        }

        if (isInside(mouseX, mouseY, innerX, delaySliderY, innerWidth, SLIDER_HEIGHT)) {
            draggingControl = DRAG_DELAY
            updateDelayFromMouse(mouseX)
            return
        }
        if (isInside(mouseX, mouseY, innerX, strengthSliderY, innerWidth, SLIDER_HEIGHT)) {
            draggingControl = DRAG_STRENGTH
            updateStrengthFromMouse(mouseX)
            return
        }
        if (isInside(mouseX, mouseY, innerX, actionRowY, halfBtnW, BUTTON_HEIGHT)) {
            if (BinauralTestSound.isAnyTestPlaying()) {
                BinauralTestSound.stopAll()
            } else {
                startSelectedTestSound()
            }
            return
        }
        if (isInside(mouseX, mouseY, rightHalfX, actionRowY, halfBtnW, BUTTON_HEIGHT)) {
            RaceOutputBridge.setCalibrationBypass(!RaceOutputBridge.isCalibrationBypass())
            return
        }
        if (isInside(mouseX, mouseY, innerX, bottomRowY, innerWidth, BUTTON_HEIGHT)) {
            closeScreen()
            return
        }

        super.mouseClicked(mouseX, mouseY, mouseButton)
    }

    override fun mouseDragged(mouseX: Int, mouseY: Int, mouseButton: Int, timeSinceLastClick: Long) {
        when (draggingControl) {
            DRAG_DELAY -> updateDelayFromMouse(mouseX)
            DRAG_STRENGTH -> updateStrengthFromMouse(mouseX)
        }
        super.mouseDragged(mouseX, mouseY, mouseButton, timeSinceLastClick)
    }

    override fun mouseReleased(mouseX: Int, mouseY: Int, mouseButton: Int) {
        draggingControl = DRAG_NONE
        super.mouseReleased(mouseX, mouseY, mouseButton)
    }

    override fun keyPressed(chr: Char, key: Int) {
        if (key == Keyboard.KEY_ESCAPE) {
            closeScreen()
            return
        }
        super.keyPressed(chr, key)
    }

    override fun removed() {
        BinauralTestSound.stopAll()
        RaceOutputBridge.clearCalibrationOverrides()
        // Persist ONCE on close so OneConfig never races back-to-back atomic file moves on Windows/OneDrive
        if (dirty) {
            dirty = false
            SoundRangeConfig.save()
        }
        super.removed()
    }

    override fun shouldPauseGame(): Boolean = false

    private fun closeScreen() {
        BinauralTestSound.stopAll()
        RaceOutputBridge.clearCalibrationOverrides()
        // removed() handles the single config save when openScreen() transitions away
        minecraft.openScreen(parentScreen)
    }

    private fun startSelectedTestSound() {
        when (testMode) {
            MODE_EAR_NULL_LEFT -> BinauralTestSound.startIsolation(rightSide = false)
            MODE_EAR_NULL_RIGHT -> BinauralTestSound.startIsolation(rightSide = true)
            else -> {
                orbitStartNs = System.nanoTime()
                currentOrbitAngleRad = 0.0f
                BinauralTestSound.startOrbit(0.0f)
            }
        }
    }

    private fun currentGuidanceSteps(): List<String> = when (testMode) {
        MODE_EAR_NULL_LEFT -> listOf(
            "1. Sit centred and pick your closest desk preset below.",
            "2. Play Test, plug your LEFT ear, and drag Delay until your RIGHT ear sounds quietest.",
            "3. Switch to 360\u00B0 Orbit and toggle A/B Compare to fine-tune Strength.",
        )
        MODE_EAR_NULL_RIGHT -> listOf(
            "1. Sit centred and pick your closest desk preset below.",
            "2. Play Test, plug your RIGHT ear, and drag Delay until your LEFT ear sounds quietest.",
            "3. Switch to 360\u00B0 Orbit and toggle A/B Compare to fine-tune Strength.",
        )
        else -> listOf(
            "1. Watch the green dot orbit around your head.",
            "2. Toggle A/B Compare (XTC ON vs OFF) to hear how wide the sound wraps.",
            "3. Lower Strength slightly if the audio sounds hollow or tinny.",
        )
    }

    private fun updateDelayFromMouse(mouseX: Int) {
        val t = ((mouseX - innerX).toDouble() / innerWidth.toDouble()).coerceIn(0.0, 1.0)
        val micros = RaceCrosstalkFilter.MIN_DELAY_MICROS +
            t * (RaceCrosstalkFilter.MAX_DELAY_MICROS - RaceCrosstalkFilter.MIN_DELAY_MICROS)
        SoundRangeConfig.raceDelayMicros = micros.roundToInt().toFloat()
        dirty = true
    }

    private fun updateStrengthFromMouse(mouseX: Int) {
        val t = ((mouseX - innerX).toDouble() / innerWidth.toDouble()).coerceIn(0.0, 1.0)
        val gain = RaceCrosstalkFilter.MIN_STRENGTH +
            t * (RaceCrosstalkFilter.MAX_STRENGTH - RaceCrosstalkFilter.MIN_STRENGTH)
        SoundRangeConfig.raceStrength = ((gain * 100.0).roundToInt() / 100.0).toFloat()
        dirty = true
    }

    private fun resolveStatus(): Pair<String, Int> {
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.currentOutputMode().usesRaceXtc) {
            return "Select Binaural Speakers mode to hear XTC" to COLOR_STATUS_WARN
        }
        if (RaceOutputBridge.isCalibrationBypass()) {
            return "A/B Bypass: XTC OFF (normal HRTF without cancellation)" to COLOR_STATUS_WARN
        }
        if (RaceOutputBridge.isPumpRunning()) {
            return "Active: ${RaceOutputBridge.getHardwareDeviceName()}" to COLOR_STATUS_OK
        }
        val err = RaceOutputBridge.getLastFailureReason()
        return if (err != null) {
            "Fallback active: $err" to COLOR_STATUS_ERR
        } else {
            "Initializing audio bridge..." to COLOR_STATUS_WARN
        }
    }

    private fun drawMiniRadar(x: Int, y: Int, size: Int) {
        GuiElement.fill(x - 1, y - 1, x + size + 1, y + size + 1, COLOR_BORDER)
        GuiElement.fill(x, y, x + size, y + size, COLOR_RADAR_BG)

        val cx = x + size / 2
        val cy = y + size / 2
        // Crosshairs
        GuiElement.fill(cx, y + 3, cx + 1, y + size - 3, 0xFF232C3D.toInt())
        GuiElement.fill(x + 3, cy, x + size - 3, cy + 1, 0xFF232C3D.toInt())
        // Center head marker
        GuiElement.fill(cx - 3, cy - 3, cx + 4, cy + 4, COLOR_RADAR_HEAD)

        val angle = when (testMode) {
            MODE_EAR_NULL_LEFT -> (-PI / 2.0).toFloat()
            MODE_EAR_NULL_RIGHT -> (PI / 2.0).toFloat()
            else -> currentOrbitAngleRad
        }
        val radius = size / 2.0 - 6.0
        val dx = (sin(angle.toDouble()) * radius).roundToInt()
        val dy = (-cos(angle.toDouble()) * radius).roundToInt()
        val dotColor = if (BinauralTestSound.isAnyTestPlaying()) COLOR_RADAR_DOT else COLOR_MUTED
        GuiElement.fill(cx + dx - 3, cy + dy - 3, cx + dx + 4, cy + dy + 4, dotColor)
    }

    private fun drawSlider(
        x: Int,
        y: Int,
        w: Int,
        fraction: Float,
        label: String,
        leftTag: String,
        rightTag: String,
    ) {
        GuiElement.fill(x - 1, y - 1, x + w + 1, y + SLIDER_HEIGHT + 1, COLOR_BORDER)
        GuiElement.fill(x, y, x + w, y + SLIDER_HEIGHT, COLOR_TRACK)
        val clamped = fraction.coerceIn(0.0f, 1.0f)
        val fillW = (w * clamped).roundToInt()
        if (fillW > 0) {
            GuiElement.fill(x, y, x + fillW, y + SLIDER_HEIGHT, COLOR_TRACK_FILL)
        }

        val handleX = (x + (w - 4) * clamped).roundToInt()
        GuiElement.fill(handleX, y + 1, handleX + 4, y + SLIDER_HEIGHT - 1, COLOR_HANDLE)

        drawCenteredString(textRenderer, label, x + w / 2, y + 6, COLOR_TEXT)

        val tagY = y + SLIDER_HEIGHT + 3
        drawString(textRenderer, leftTag, x, tagY, COLOR_MUTED)
        val rightW = textRenderer.getWidth(rightTag)
        drawString(textRenderer, rightTag, x + w - rightW, tagY, COLOR_MUTED)
    }

    private enum class ButtonStyle { NORMAL, SELECTED, ACTIVE, WARN }

    private fun drawButton(
        x: Int,
        y: Int,
        w: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        style: ButtonStyle,
    ) {
        val hovered = isInside(mouseX, mouseY, x, y, w, BUTTON_HEIGHT)
        val bg = when (style) {
            ButtonStyle.ACTIVE -> if (hovered) COLOR_BTN_ACTIVE_HOVER else COLOR_BTN_ACTIVE
            ButtonStyle.WARN -> if (hovered) COLOR_BTN_WARN_HOVER else COLOR_BTN_WARN
            ButtonStyle.SELECTED -> if (hovered) COLOR_TRACK_FILL else COLOR_BTN_SELECTED
            ButtonStyle.NORMAL -> if (hovered) COLOR_BTN_HOVER else COLOR_BTN
        }
        GuiElement.fill(x - 1, y - 1, x + w + 1, y + BUTTON_HEIGHT + 1, COLOR_BORDER)
        GuiElement.fill(x, y, x + w, y + BUTTON_HEIGHT, bg)
        drawCenteredString(textRenderer, label, x + w / 2, y + 5, COLOR_TEXT)
    }

    private fun isInside(mouseX: Int, mouseY: Int, x: Int, y: Int, w: Int, h: Int): Boolean =
        mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h
}
