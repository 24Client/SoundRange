package org.polyfrost.soundrange.client

import net.minecraft.client.gui.GuiElement
import net.minecraft.client.gui.screen.Screen
import org.lwjgl.input.Keyboard
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Interactive setup guide for tuning RACE crosstalk cancellation delay and strength
 * while listening to a live dry broadband test sound through the HRTF + RACE chain.
 */
class BinauralCalibrationScreen(
    private val parentScreen: Screen?,
) : Screen() {
    companion object {
        private const val PANEL_WIDTH = 368
        private const val PADDING = 16
        private const val SLIDER_HEIGHT = 20
        private const val BUTTON_HEIGHT = 20

        private const val COLOR_BACKDROP = 0xB8080A10.toInt()
        private const val COLOR_PANEL = 0xF0151923.toInt()
        private const val COLOR_BORDER = 0xFF333D52.toInt()
        private const val COLOR_TRACK = 0xFF232A3A.toInt()
        private const val COLOR_TRACK_FILL = 0xFF3F7EE8.toInt()
        private const val COLOR_HANDLE = 0xFFF2F6FF.toInt()
        private const val COLOR_BTN = 0xFF232B3D.toInt()
        private const val COLOR_BTN_HOVER = 0xFF313D57.toInt()
        private const val COLOR_BTN_ACTIVE = 0xFF226845.toInt()
        private const val COLOR_BTN_ACTIVE_HOVER = 0xFF2B8257.toInt()
        private const val COLOR_TEXT = 0xFFF2F5FA.toInt()
        private const val COLOR_MUTED = 0xFFB0B9CC.toInt()
        private const val COLOR_STATUS_OK = 0xFF63D992.toInt()
        private const val COLOR_STATUS_WARN = 0xFFF2BC57.toInt()
        private const val COLOR_STATUS_ERR = 0xFFFF6B6B.toInt()

        private const val DRAG_NONE = 0
        private const val DRAG_DELAY = 1
        private const val DRAG_STRENGTH = 2

        private val GUIDANCE_STEPS = listOf(
            "1. Sit centred directly between your speakers.",
            "2. Click 'Play Test Sound' and slowly drag the Delay slider.",
            "3. Stop when the sound detaches from the left speaker and feels like it is floating right next to your left ear.",
            "4. If the audio sounds hollow or tinny, lower the Cancellation Strength slightly.",
        )
    }

    private var draggingControl = DRAG_NONE
    private var testSideRight = false

    private var panelX = 0
    private var panelY = 0
    private var panelHeight = 264
    private var innerX = 0
    private var innerWidth = 0
    private var wrappedGuidance: List<List<String>> = emptyList()

    private var delaySliderY = 0
    private var strengthSliderY = 0
    private var row1Y = 0
    private var row2Y = 0
    private var halfButtonWidth = 0
    private var rightButtonX = 0

    override fun init() {
        super.init()
        innerWidth = PANEL_WIDTH - PADDING * 2
        wrappedGuidance = GUIDANCE_STEPS.map { textRenderer.split(it, innerWidth) }

        val guidanceLines = wrappedGuidance.sumOf { it.size }
        val guidanceHeight = guidanceLines * 10 + (GUIDANCE_STEPS.size - 1) * 2
        val controlsTopOffset = 41 + guidanceHeight + 10
        panelHeight = controlsTopOffset + 124

        panelX = (width - PANEL_WIDTH) / 2
        panelY = (height - panelHeight) / 2
        innerX = panelX + PADDING

        delaySliderY = panelY + controlsTopOffset
        strengthSliderY = delaySliderY + 38
        row1Y = strengthSliderY + 36
        row2Y = row1Y + 26
        halfButtonWidth = (innerWidth - 8) / 2
        rightButtonX = innerX + halfButtonWidth + 8
    }

    override fun render(mouseX: Int, mouseY: Int, tickDelta: Float) {
        GuiElement.fill(0, 0, width, height, COLOR_BACKDROP)

        // Outer border & card background
        GuiElement.fill(panelX - 1, panelY - 1, panelX + PANEL_WIDTH + 1, panelY + panelHeight + 1, COLOR_BORDER)
        GuiElement.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + panelHeight, COLOR_PANEL)

        // Title & active bridge status
        drawCenteredString(textRenderer, "Binaural Speakers Calibration", width / 2, panelY + 12, COLOR_TEXT)

        val (statusText, statusColor) = resolveStatus()
        drawCenteredString(textRenderer, statusText, width / 2, panelY + 25, statusColor)

        // Wrapped concise 4-step instructions
        var lineY = panelY + 41
        for (wrapped in wrappedGuidance) {
            for (line in wrapped) {
                drawString(textRenderer, line, innerX, lineY, COLOR_MUTED)
                lineY += 10
            }
            lineY += 2
        }

        // Delay slider (50 - 250 us)
        val delayUs = SoundRangeConfig.raceDelayMicros.toDouble()
            .coerceIn(RaceCrosstalkFilter.MIN_DELAY_MICROS, RaceCrosstalkFilter.MAX_DELAY_MICROS)
        val delayFraction = (
            (delayUs - RaceCrosstalkFilter.MIN_DELAY_MICROS) /
                (RaceCrosstalkFilter.MAX_DELAY_MICROS - RaceCrosstalkFilter.MIN_DELAY_MICROS)
            ).toFloat()
        val delayLabel = "Speaker Delay: ${delayUs.roundToInt()} \u00B5s"
        drawSlider(
            x = innerX,
            y = delaySliderY,
            w = innerWidth,
            fraction = delayFraction,
            label = delayLabel,
            leftTag = "Narrow (50 \u00B5s)",
            rightTag = "Wide (250 \u00B5s)",
        )

        // Cancellation Strength slider (0.30 - 0.85)
        val strength = SoundRangeConfig.raceStrength.toDouble()
            .coerceIn(RaceCrosstalkFilter.MIN_STRENGTH, RaceCrosstalkFilter.MAX_STRENGTH)
        val strengthFraction = (
            (strength - RaceCrosstalkFilter.MIN_STRENGTH) /
                (RaceCrosstalkFilter.MAX_STRENGTH - RaceCrosstalkFilter.MIN_STRENGTH)
            ).toFloat()
        val strengthLabel = String.format(Locale.ROOT, "Cancellation Strength: %.2f", strength)
        drawSlider(
            x = innerX,
            y = strengthSliderY,
            w = innerWidth,
            fraction = strengthFraction,
            label = strengthLabel,
            leftTag = "0.30",
            rightTag = "0.85",
        )

        // Row 1: Play/Stop Test Sound + Side Toggle
        val playing = BinauralTestSound.isPlaying()
        drawButton(
            x = innerX,
            y = row1Y,
            w = halfButtonWidth,
            label = if (playing) "Stop Test Sound" else "Play Test Sound",
            mouseX = mouseX,
            mouseY = mouseY,
            active = playing,
        )
        drawButton(
            x = rightButtonX,
            y = row1Y,
            w = halfButtonWidth,
            label = if (testSideRight) "Test Side: Right" else "Test Side: Left",
            mouseX = mouseX,
            mouseY = mouseY,
            active = false,
        )

        // Row 2: Reset Defaults + Done
        drawButton(
            x = innerX,
            y = row2Y,
            w = halfButtonWidth,
            label = "Reset Defaults",
            mouseX = mouseX,
            mouseY = mouseY,
            active = false,
        )
        drawButton(
            x = rightButtonX,
            y = row2Y,
            w = halfButtonWidth,
            label = "Done",
            mouseX = mouseX,
            mouseY = mouseY,
            active = false,
        )

        super.render(mouseX, mouseY, tickDelta)
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton != 0) {
            super.mouseClicked(mouseX, mouseY, mouseButton)
            return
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
        if (isInside(mouseX, mouseY, innerX, row1Y, halfButtonWidth, BUTTON_HEIGHT)) {
            if (BinauralTestSound.isPlaying()) {
                BinauralTestSound.stop()
            } else {
                BinauralTestSound.start(testSideRight)
            }
            return
        }
        if (isInside(mouseX, mouseY, rightButtonX, row1Y, halfButtonWidth, BUTTON_HEIGHT)) {
            testSideRight = !testSideRight
            BinauralTestSound.setSide(testSideRight)
            return
        }
        if (isInside(mouseX, mouseY, innerX, row2Y, halfButtonWidth, BUTTON_HEIGHT)) {
            SoundRangeConfig.raceDelayMicros = RaceCrosstalkFilter.DEFAULT_DELAY_MICROS.toFloat()
            SoundRangeConfig.raceStrength = RaceCrosstalkFilter.DEFAULT_STRENGTH.toFloat()
            SoundRangeConfig.save()
            return
        }
        if (isInside(mouseX, mouseY, rightButtonX, row2Y, halfButtonWidth, BUTTON_HEIGHT)) {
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
        if (draggingControl != DRAG_NONE) {
            draggingControl = DRAG_NONE
            SoundRangeConfig.save()
        }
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
        BinauralTestSound.stop()
        SoundRangeConfig.save()
        super.removed()
    }

    override fun shouldPauseGame(): Boolean = false

    private fun closeScreen() {
        BinauralTestSound.stop()
        SoundRangeConfig.save()
        minecraft.openScreen(parentScreen)
    }

    private fun updateDelayFromMouse(mouseX: Int) {
        val t = ((mouseX - innerX).toDouble() / innerWidth.toDouble()).coerceIn(0.0, 1.0)
        val micros = RaceCrosstalkFilter.MIN_DELAY_MICROS +
            t * (RaceCrosstalkFilter.MAX_DELAY_MICROS - RaceCrosstalkFilter.MIN_DELAY_MICROS)
        SoundRangeConfig.raceDelayMicros = micros.toFloat()
    }

    private fun updateStrengthFromMouse(mouseX: Int) {
        val t = ((mouseX - innerX).toDouble() / innerWidth.toDouble()).coerceIn(0.0, 1.0)
        val gain = RaceCrosstalkFilter.MIN_STRENGTH +
            t * (RaceCrosstalkFilter.MAX_STRENGTH - RaceCrosstalkFilter.MIN_STRENGTH)
        SoundRangeConfig.raceStrength = ((gain * 100.0).roundToInt() / 100.0).toFloat()
    }

    private fun resolveStatus(): Pair<String, Int> {
        if (!SoundRangeConfig.enabled || !SoundRangeConfig.currentOutputMode().usesRaceXtc) {
            return "Switch Audio Output Mode to Binaural Speakers to hear XTC" to COLOR_STATUS_WARN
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

    private fun drawSlider(
        x: Int,
        y: Int,
        w: Int,
        fraction: Float,
        label: String,
        leftTag: String,
        rightTag: String,
    ) {
        // Track & filled portion
        GuiElement.fill(x - 1, y - 1, x + w + 1, y + SLIDER_HEIGHT + 1, COLOR_BORDER)
        GuiElement.fill(x, y, x + w, y + SLIDER_HEIGHT, COLOR_TRACK)
        val clamped = fraction.coerceIn(0.0f, 1.0f)
        val fillW = (w * clamped).roundToInt()
        if (fillW > 0) {
            GuiElement.fill(x, y, x + fillW, y + SLIDER_HEIGHT, COLOR_TRACK_FILL)
        }

        // Thumb handle
        val handleX = (x + (w - 4) * clamped).roundToInt()
        GuiElement.fill(handleX, y + 1, handleX + 4, y + SLIDER_HEIGHT - 1, COLOR_HANDLE)

        // Centered label inside slider
        drawCenteredString(textRenderer, label, x + w / 2, y + 6, COLOR_TEXT)

        // Small endpoint tags underneath
        val tagY = y + SLIDER_HEIGHT + 3
        drawString(textRenderer, leftTag, x, tagY, COLOR_MUTED)
        val rightW = textRenderer.getWidth(rightTag)
        drawString(textRenderer, rightTag, x + w - rightW, tagY, COLOR_MUTED)
    }

    private fun drawButton(
        x: Int,
        y: Int,
        w: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        active: Boolean,
    ) {
        val hovered = isInside(mouseX, mouseY, x, y, w, BUTTON_HEIGHT)
        val bg = when {
            active && hovered -> COLOR_BTN_ACTIVE_HOVER
            active -> COLOR_BTN_ACTIVE
            hovered -> COLOR_BTN_HOVER
            else -> COLOR_BTN
        }
        GuiElement.fill(x - 1, y - 1, x + w + 1, y + BUTTON_HEIGHT + 1, COLOR_BORDER)
        GuiElement.fill(x, y, x + w, y + BUTTON_HEIGHT, bg)
        drawCenteredString(textRenderer, label, x + w / 2, y + 6, COLOR_TEXT)
    }

    private fun isInside(mouseX: Int, mouseY: Int, x: Int, y: Int, w: Int, h: Int): Boolean =
        mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h
}
