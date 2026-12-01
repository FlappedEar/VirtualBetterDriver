package com.flappedear.vbd.app

import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.Path2D
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingConstants
import javax.swing.Timer
import javax.swing.text.View
import kotlin.math.roundToInt

internal val ground = Color(0x15191D)
internal val surface = Color(0x21272C)
internal val ink = Color(0xF5F5EF)
internal val muted = Color(0xA8B1B6)
internal val amber = Color(0xF4B75C)
internal val mint = Color(0x84D7BA)
internal val coral = Color(0xE99481)
internal val rule = Color(0x394147)

internal fun lapTime(micros: Long?): String {
    if (micros == null || micros < 0) return "–:––.–––"
    val ms = micros / 1000
    return "%d:%02d.%03d".format(Locale.ROOT, ms / 60000, ms / 1000 % 60, ms % 1000)
}

internal fun label(text: String, size: Int, color: Color = ink, bold: Boolean = false) = JLabel(text).apply {
    putClientProperty("html.disable", true)
    font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size)
    foreground = color
}

internal fun digits(text: String, size: Int, color: Color = ink) = label(text, size, color).apply {
    font = Font(Font.MONOSPACED, Font.BOLD, size)
}

internal fun panel(layout: java.awt.LayoutManager) = JPanel(layout).apply { isOpaque = false }
internal fun pad(y: Int, x: Int) = BorderFactory.createEmptyBorder(y, x, y, x)

private enum class Symbol { BRAND, SOUND, MUTED, PIN, EXPAND, SHRINK }

private class Mark(val symbol: Symbol, val color: Color) : Icon {
    override fun getIconWidth() = 20
    override fun getIconHeight() = 20
    override fun paintIcon(c: Component, graphics: Graphics, x: Int, y: Int) {
        val g = graphics.create() as Graphics2D
        g.translate(x, y)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.color = color
        fun path(vararg points: Int, fill: Boolean = false) {
            val p = Path2D.Float()
            p.moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) p.lineTo(points[i].toFloat(), points[i + 1].toFloat())
            if (fill) {
                p.closePath()
                g.fill(p)
            } else {
                g.draw(p)
            }
        }
        when (symbol) {
            Symbol.BRAND -> {
                path(0, 4, 5, 4, 9, 12, 14, 4, 20, 4, 10, 18, 7, 18, fill = true)
            }
            Symbol.SOUND, Symbol.MUTED -> {
                path(2, 8, 6, 8, 10, 4, 10, 16, 6, 12, 2, 12, 2, 8)
                if (symbol == Symbol.MUTED) {
                    path(13, 8, 18, 13)
                    path(18, 8, 13, 13)
                } else {
                    g.drawArc(8, 5, 7, 10, -53, 106)
                    g.drawArc(6, 2, 13, 16, -48, 96)
                }
            }
            Symbol.PIN -> {
                path(7, 3, 14, 3, 13, 5, 13, 9, 16, 12, 5, 12, 8, 9, 8, 5, 7, 3)
                path(10, 13, 10, 18)
            }
            Symbol.EXPAND -> {
                path(11, 3, 17, 3, 17, 9)
                path(17, 3, 11, 9)
                path(9, 17, 3, 17, 3, 11)
                path(3, 17, 9, 11)
            }
            Symbol.SHRINK -> {
                path(17, 9, 11, 9, 11, 3)
                path(11, 9, 17, 3)
                path(3, 11, 9, 11, 9, 17)
                path(9, 11, 3, 17)
            }
        }
        g.dispose()
    }
}

private fun iconButton(action: () -> Unit) = JButton().apply {
    preferredSize = Dimension(30, 28)
    putClientProperty("JButton.buttonType", "toolBarButton")
    margin = java.awt.Insets(0, 0, 0, 0)
    addActionListener { action() }
}

private fun JButton.describe(symbol: Symbol, hint: String, active: Boolean = false) {
    icon = Mark(symbol, if (active) amber else muted)
    toolTipText = hint
    accessibleContext.accessibleName = hint
}

private class Meter(name: String, private val tint: Color) : JPanel(BorderLayout(0, 5)) {
    private val value = label("—", 11, ink, true)
    private var percent: Int? = null
    private val bar = object : JComponent() {
        override fun paintComponent(g: Graphics) {
            g.color = rule
            g.fillRoundRect(0, 0, width, height, 4, 4)
            percent?.let {
                g.color = tint
                g.fillRoundRect(0, 0, width * it / 100, height, 4, 4)
            }
        }
    }

    init {
        isOpaque = false
        add(panel(BorderLayout(4, 0)).apply {
            add(label(name, 10, muted, true), BorderLayout.WEST)
            add(value, BorderLayout.EAST)
        })
        bar.preferredSize = Dimension(1, 4)
        add(bar, BorderLayout.SOUTH)
    }

    fun set(raw: Double) {
        val next = raw.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)?.roundToInt()
        if (next == percent) return
        percent = next
        value.text = next?.let { "$it%" } ?: "—"
        bar.repaint()
    }
}

/** FBBD-494: one live display for both the ordinary window and its compact driving layout. */
internal class DrivePanel(onMute: () -> Unit, onPin: () -> Unit, onResize: () -> Unit) : JPanel(BorderLayout(0, 10)) {
    private val sound = iconButton(onMute)
    private val pin = iconButton(onPin)
    private val resize = iconButton(onResize)
    private val source = label("●  CZUWANIE", 10, muted, true)
    private val track = label("Czekam na iRacing", 13, ink, true)
    private val caption = label("BIEŻĄCE OKRĄŻENIE", 10, muted, true)
    private val smallTime = digits("", 13, muted)
    private val current = digits(lapTime(null), 40)
    private val message = JTextArea().apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.SANS_SERIF, Font.BOLD, 21)
        foreground = ink
        border = null
    }
    private var cueSize = 21
    private val cards = panel(CardLayout()).apply {
        add(current, "clock")
        add(JScrollPane(message, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER).apply {
            isOpaque = false
            viewport.isOpaque = false
            border = null
            isFocusable = false
        }, "cue")
    }
    private val car = label("", 13, muted)
    private val previousCue = label("", 16, muted)
    private val details = panel(BorderLayout(0, 4)).apply {
        add(car, BorderLayout.NORTH)
        add(previousCue)
    }
    private val last = digits(lapTime(null), 17)
    private val best = digits(lapTime(null), 17, amber)
    private val change = digits("—", 17)
    private val count = label("", 11, muted)
    private var previousLap: Long? = null
    private val speed = digits("—", 17)
    private val gear = digits("—", 17)
    private val gas = Meter("GAZ", mint)
    private val brake = Meter("HAM.", coral)
    private var active = false
    private var hasCue = false
    private var ended = false
    private var statusColor = muted
    private var laps = 0
    private var connectionText = "Czekam na iRacing"
    private var cornerStatus = ""
    private val cueTimer = Timer(8000) { showClock() }.apply { isRepeats = false }

    init {
        cards.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = fitCue()
        })
        background = ground
        border = pad(12, 14)
        val header = panel(BorderLayout(6, 0)).apply {
            add(label("Virtual BetterDriver", 14, ink, true).apply {
                icon = Mark(Symbol.BRAND, amber)
                iconTextGap = 7
            })
            add(panel(FlowLayout(FlowLayout.RIGHT, 1, 0)).apply {
                add(sound)
                add(pin)
                add(resize)
            }, BorderLayout.EAST)
        }
        add(header, BorderLayout.NORTH)
        val center = panel(BorderLayout(0, 8))
        center.add(panel(BorderLayout(8, 0)).apply {
            add(track)
            add(panel(FlowLayout(FlowLayout.RIGHT, 5, 0)).apply {
                add(count)
                add(source)
            }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        val face = object : JPanel(BorderLayout(0, 3)) {
            override fun paintComponent(graphics: Graphics) {
                val g = graphics.create() as Graphics2D
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.color = surface
                g.fillRoundRect(0, 0, width, height, 12, 12)
                g.color = if (hasCue) amber else rule
                g.fillRoundRect(0, 13, 3, height - 26, 3, 3)
                g.dispose()
            }
        }.apply {
            isOpaque = false
            border = pad(8, 13)
            add(panel(BorderLayout()).apply {
                add(caption)
                add(smallTime, BorderLayout.EAST)
            }, BorderLayout.NORTH)
            add(cards)
            add(details, BorderLayout.SOUTH)
        }
        center.add(face)
        center.add(panel(GridLayout(1, 3, 9, 0)).apply {
            add(stat("OSTATNIE", last))
            add(stat("NAJLEPSZE", best))
            add(stat("DO POPRZ.", change).apply {
                toolTipText = "Różnica między ostatnim a poprzednim ukończonym okrążeniem"
            })
        }, BorderLayout.SOUTH)
        add(center)
        add(panel(BorderLayout(16, 0)).apply {
            border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, rule), pad(5, 0))
            add(panel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                speed.preferredSize = Dimension(34, speed.preferredSize.height)
                speed.horizontalAlignment = SwingConstants.RIGHT
                add(speed)
                add(label("km/h", 11, muted))
                add(Box.createHorizontalStrut(4))
                gear.preferredSize = Dimension(16, gear.preferredSize.height)
                gear.horizontalAlignment = SwingConstants.RIGHT
                add(gear)
                add(label("bieg", 11, muted))
            }, BorderLayout.WEST)
            add(panel(GridLayout(1, 2, 12, 0)).apply {
                add(gas)
                add(brake)
            })
        }, BorderLayout.SOUTH)
        controls(compact = true, pinned = true, mutedVoice = false)
    }

    private fun stat(name: String, number: JLabel) = panel(BorderLayout(0, 1)).apply {
        add(label(name, 10, muted, true), BorderLayout.NORTH)
        add(number)
    }

    fun controls(compact: Boolean, pinned: Boolean, mutedVoice: Boolean) {
        border = if (compact) pad(12, 14) else pad(26, 30)
        current.font = current.font.deriveFont(if (compact) 40f else 68f)
        cueSize = if (compact) 21 else 34
        fitCue()
        track.font = track.font.deriveFont(if (compact) 13f else 24f)
        listOf(last, best, change).forEach { it.font = it.font.deriveFont(if (compact) 17f else 30f) }
        details.isVisible = !compact
        sound.describe(
            if (mutedVoice) Symbol.MUTED else Symbol.SOUND,
            if (mutedVoice) "Włącz głos coacha" else "Wycisz coacha",
            mutedVoice,
        )
        pin.isVisible = compact
        pin.isEnabled = !java.awt.GraphicsEnvironment.isHeadless() && java.awt.Toolkit.getDefaultToolkit().isAlwaysOnTopSupported
        val pinHint = when {
            !pin.isEnabled -> "Przypinanie okien niedostępne"
            pinned -> "Odepnij okno"
            else -> "Przypnij nad innymi oknami"
        }
        pin.describe(Symbol.PIN, pinHint, pinned && pin.isEnabled)
        resize.describe(if (compact) Symbol.EXPAND else Symbol.SHRINK, if (compact) "Pełny widok" else "Widok kompaktowy")
    }

    fun connection(text: String) {
        connectionText = text
        if (!active && !ended) {
            track.text = text
            track.toolTipText = text
        }
    }

    fun start(trackName: String, car: String, replay: Boolean) {
        active = true
        ended = false
        statusColor = muted
        previousCue.text = ""
        this.car.text = car
        laps = 0
        cornerStatus = ""
        track.text = trackName
        track.toolTipText = "$trackName · $car"
        source.text = if (replay) "●  PLIK IBT" else "●  NA ŻYWO"
        source.foreground = if (replay) amber else mint
        last.text = lapTime(null)
        best.text = lapTime(null)
        previousLap = null
        change.text = "—"
        change.foreground = muted
        count.text = "0 okr."
        running(null, Double.NaN, Double.NaN, Double.NaN, null)
        showClock()
    }

    fun finish(summary: String) {
        active = false
        ended = true
        statusColor = muted
        cornerStatus = ""
        running(null, Double.NaN, Double.NaN, Double.NaN, null)
        showClock()
        track.text = summary
        track.toolTipText = "$summary · $connectionText"
        current.text = best.text
        caption.text = "NAJLEPSZE OKRĄŻENIE SESJI"
        source.text = "●  KONIEC"
        source.foreground = muted
    }

    fun lap(lastMicros: Long, bestMicros: Long) {
        if (!active) return
        laps++
        count.text = "$laps okr."
        previousLap?.let { previous ->
            val deltaMillis = lastMicros / 1000 - previous / 1000
            change.text = "%+.3f s".format(Locale.ROOT, deltaMillis / 1000.0).replace('-', '−')
            change.foreground = when {
                deltaMillis < 0 -> mint
                deltaMillis > 0 -> coral
                else -> muted
            }
        }
        previousLap = lastMicros
        last.text = lapTime(lastMicros)
        best.text = lapTime(bestMicros)
    }

    fun running(micros: Long?, kmh: Double, throttle: Double, brakePct: Double, gearValue: Int?) {
        if (hasCue && micros == null && !kmh.isFinite() && gearValue == null && !throttle.isFinite() && !brakePct.isFinite()) {
            showClock()
        }
        val time = lapTime(micros)
        current.text = time
        if (hasCue) smallTime.text = time
        speed.text = kmh.takeIf { it.isFinite() }?.roundToInt()?.toString() ?: "—"
        gear.text = when (gearValue) {
            null -> "—"
            -1 -> "R"
            0 -> "N"
            else -> gearValue.toString()
        }
        gas.set(throttle)
        brake.set(brakePct)
    }

    fun cue(text: String) {
        if (!active || text.isBlank()) return
        hasCue = true
        caption.text = "COACH"
        caption.foreground = amber
        smallTime.text = current.text
        message.text = text
        message.toolTipText = text
        message.caretPosition = 0
        previousCue.text = "Ostatnia wskazówka · $text"
        previousCue.toolTipText = text
        previousCue.isVisible = false
        (cards.layout as CardLayout).show(cards, "cue")
        fitCue()
        cueTimer.restart()
        repaint()
    }

    private fun fitCue() {
        if (!hasCue || cards.width < 1 || cards.height < 1) return
        val insets = message.insets
        val width = (cards.width - insets.left - insets.right - 2).coerceAtLeast(1)
        val height = cards.height - insets.top - insets.bottom - 2
        for (size in cueSize downTo 14) {
            message.font = message.font.deriveFont(size.toFloat())
            val view = message.ui.getRootView(message)
            view.setSize(width.toFloat(), Float.MAX_VALUE)
            if (view.getPreferredSpan(View.Y_AXIS) <= height) break
        }
    }

    fun status(text: String, praise: Boolean, dim: Boolean) {
        if (!active) return
        statusColor = when {
            praise -> mint
            dim -> muted
            else -> ink
        }
        cornerStatus = text
        if (!hasCue) clockCaption()
    }

    private fun clockCaption() {
        caption.text = if (cornerStatus.isEmpty()) "BIEŻĄCE OKRĄŻENIE" else "BIEŻĄCE OKRĄŻENIE   ·   $cornerStatus"
        caption.foreground = if (cornerStatus.isEmpty()) muted else statusColor
        caption.toolTipText = cornerStatus.ifEmpty { null }
    }

    private fun showClock() {
        cueTimer.stop()
        hasCue = false
        clockCaption()
        smallTime.text = ""
        previousCue.isVisible = previousCue.text.isNotEmpty()
        (cards.layout as CardLayout).show(cards, "clock")
        repaint()
    }
}
