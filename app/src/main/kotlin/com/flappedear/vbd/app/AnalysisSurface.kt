package com.flappedear.vbd.app

import com.flappedear.betterdriver.analysis.review.ReviewLap
import com.flappedear.vbd.coach.SessionReport
import com.flappedear.vbd.coach.SessionReports
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val analysisGround = Color(0x16191B)
internal val signal = Color(0xDBF65E)
internal val paper = Color(0xE2E4DA)
internal val printInk = Color(0x202723)
internal val printMuted = Color(0x515C56)
private val tile = Color(0x202427)
private val edge = Color(0x393E40)

internal class NavigationIcon(private val page: String) : javax.swing.Icon {
    override fun getIconWidth() = 18
    override fun getIconHeight() = 18
    override fun paintIcon(c: java.awt.Component, graphics: Graphics, x: Int, y: Int) {
        val g = graphics.create() as Graphics2D
        g.translate(x, y)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = c.foreground
        g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        when (page) {
            "drive" -> {
                g.drawArc(2, 3, 14, 14, 10, 160)
                g.drawLine(9, 11, 12, 7)
                g.drawLine(3, 14, 15, 14)
            }
            "sessions" -> {
                g.drawRoundRect(2, 3, 14, 12, 3, 3)
                for (yy in listOf(7, 11)) g.drawLine(5, yy, 12, yy)
            }
            "analysis" -> {
                g.drawLine(2, 15, 16, 15)
                g.drawPolyline(intArrayOf(2, 6, 9, 15), intArrayOf(11, 7, 9, 3), 4)
            }
            "coach" -> {
                g.drawRoundRect(2, 2, 14, 11, 5, 5)
                g.drawLine(5, 14, 5, 16)
                g.drawLine(5, 16, 9, 13)
                g.drawLine(6, 7, 12, 7)
            }
        }
        g.dispose()
    }
}

internal fun analysisTab(name: String, action: () -> Unit) = object : JToggleButton(name) {
    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        if (isSelected || model.isRollover) {
            g.color = if (isSelected) Color(0x3B422C) else tile
            g.fillRoundRect(0, 1, width - 1, height - 2, 8, 8)
        }
        if (isFocusOwner) {
            g.color = muted
            g.drawRoundRect(1, 2, width - 3, height - 4, 8, 8)
        }
        g.dispose()
        super.paintComponent(graphics)
    }
}.apply {
    isContentAreaFilled = false
    isBorderPainted = false
    isFocusPainted = false
    isOpaque = false
    font = AppType.body(13, true)
    border = pad(8, 10)
    foreground = muted
    addChangeListener { foreground = if (isSelected) signal else muted }
    addActionListener { action() }
}

internal open class AnalysisSurface : JPanel(BorderLayout(0, 10)) {
    init {
        isOpaque = false
        alignmentX = java.awt.Component.LEFT_ALIGNMENT
        border = pad(16, 18)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = tile
        g.fillRoundRect(0, 0, width - 1, height - 1, 10, 10)
        g.color = edge
        g.drawRoundRect(0, 0, width - 1, height - 1, 10, 10)
        g.dispose()
    }
}

/** FBBD-506: times and their lap-to-lap context share one visual scale. */
internal fun timingOverview(r: SessionReport, openLap: (Int) -> Unit): JComponent {
    val best = r.laps.firstOrNull { it.fastest }
    val ticket = object : JPanel(BorderLayout(0, 0)) {
        override fun paintComponent(graphics: Graphics) {
            val g = graphics.create() as Graphics2D
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = signal
            val plate = Path2D.Float().apply {
                moveTo(0f, 0f); lineTo(width.toFloat(), 0f)
                lineTo(width - 23f, height.toFloat()); lineTo(0f, height.toFloat()); closePath()
            }
            g.fill(plate)
            g.dispose()
        }
    }.apply {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(12, 20, 14, 47)
        add(label("Najlepsze okrążenie", 14, printInk, true), BorderLayout.NORTH)
        add(digits(r.bestLapSeconds?.let(SessionReports::lapTime) ?: "—", 59, printInk).apply {
            font = AppType.race(59)
            border = pad(0, 3)
        })
        add(label(best?.let { "Okrążenie ${it.number}" } ?: "Brak zaliczonego czasu", 13, printInk), BorderLayout.SOUTH)
    }
    fun metric(name: String, value: String, tip: String) = panel(BorderLayout(6, 0)).apply {
        add(label(name, 12, muted), BorderLayout.NORTH)
        add(digits(value, 25))
        toolTipText = tip
    }
    val metrics = panel(GridLayout(1, 3, 12, 0)).apply {
        border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, edge),
            BorderFactory.createEmptyBorder(8, 20, 9, 15))
        add(metric("Teoretyczne", r.theoreticalBestSeconds?.let(SessionReports::lapTime) ?: "—", "Suma najlepszych odcinków tej sesji"))
        add(metric("Typowe", r.typicalLapSeconds?.let(SessionReports::lapTime) ?: "—", "Mediana czasów. Rozrzut: ${r.lapSpreadSeconds?.let(SessionReports::seconds) ?: "—"}"))
        add(metric("Zaliczone okrążenia", "${r.laps.count { it.counts }} / ${r.laps.size}", "Zaliczone spośród wszystkich zmierzonych okrążeń"))
    }
    return JPanel(BorderLayout()).apply {
        background = tile
        alignmentX = java.awt.Component.LEFT_ALIGNMENT
        add(panel(BorderLayout(18, 0)).apply {
            add(ticket, BorderLayout.WEST)
            add(panel(BorderLayout()).apply { border = pad(13, 14); add(LapTrend(r.laps, openLap)) })
        })
        add(metrics, BorderLayout.SOUTH)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }
}

private class LapTrend(private val laps: List<ReviewLap>, private val open: (Int) -> Unit) : JComponent() {
    private val valid = laps.indices.filter { laps[it].counts && laps[it].seconds.isFinite() }
    private var hover: Int? = null
    private val left = 5
    private val right = 62

    init {
        preferredSize = Dimension(240, 100)
        minimumSize = Dimension(100, 100)
        toolTipText = "Czasy zaliczonych okrążeń"
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val i = nearest(e)
                if (hover != i) { hover = i; repaint() }
                cursor = if (i == null) java.awt.Cursor.getDefaultCursor() else java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
            }
            override fun mouseExited(e: MouseEvent) { hover = null; repaint() }
            override fun mouseClicked(e: MouseEvent) { if (javax.swing.SwingUtilities.isLeftMouseButton(e)) nearest(e)?.let(open) }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun x(i: Int): Float {
        val fraction = if (laps.size < 2) .5f else i.toFloat() / laps.lastIndex
        return left + fraction * (width - right - left)
    }

    private fun nearest(e: MouseEvent): Int? {
        if (width <= left + right || e.y !in 18..(height - 14)) return null
        return valid.minByOrNull { abs(x(it) - e.x) }?.takeIf { abs(x(it) - e.x) < 14 }
    }

    override fun getToolTipText(e: MouseEvent): String? = nearest(e)?.let {
        "Okrążenie ${laps[it].number} · ${SessionReports.lapTime(laps[it].seconds)}"
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.font = AppType.body(12, true)
            g.color = muted
            g.drawString("Tempo okrążeń", left, 12)
            if (valid.isEmpty() || width <= left + right) return
            val top = 24
            val bottom = height - 20
            val low = valid.minOf { laps[it].seconds }
            val high = valid.maxOf { laps[it].seconds }
            val span = high - low
            fun y(i: Int) = if (high == low) (top + bottom) / 2f else
                (top + (high - laps[i].seconds) / span * (bottom - top)).toFloat()
            g.font = AppType.body(11)
            val marks = if (high == low) listOf((top + bottom) / 2 to low) else listOf(top to high, bottom to low)
            for ((yy, seconds) in marks) {
                g.color = edge
                g.drawLine(left, yy, width - right + 2, yy)
                g.color = muted
                g.drawString(SessionReports.lapTime(seconds), width - right + 7, yy + 3)
            }
            val path = Path2D.Float()
            for ((n, i) in valid.withIndex()) {
                if (n == 0 || valid[n - 1] + 1 != i) path.moveTo(x(i), y(i)) else path.lineTo(x(i), y(i))
            }
            // Fill each uninterrupted run separately, keeping excluded laps as gaps.
            var start = 0
            for (end in valid.indices) {
                if (end != valid.lastIndex && valid[end + 1] == valid[end] + 1) continue
                val fill = Path2D.Float()
                fill.moveTo(x(valid[start]), bottom.toFloat())
                for (j in start..end) fill.lineTo(x(valid[j]), y(valid[j]))
                fill.lineTo(x(valid[end]), bottom.toFloat())
                fill.closePath()
                g.paint = GradientPaint(0f, top.toFloat(), Color(219, 246, 94, 58), 0f, bottom.toFloat(), Color(219, 246, 94, 4))
                g.fill(fill)
                start = end + 1
            }
            g.color = signal
            g.stroke = BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(path)
            for (i in valid) {
                val highlighted = laps[i].fastest || i == hover
                val radius = if (highlighted) 4.5 else min(2.5, max(1.0, (width - right).toDouble() / laps.size / 4))
                g.color = if (laps[i].fastest) ink else signal
                if (highlighted) {
                    g.color = Color(g.color.red, g.color.green, g.color.blue, 50)
                    g.fill(Ellipse2D.Double(x(i) - 8.0, y(i) - 8.0, 16.0, 16.0))
                }
                g.color = if (laps[i].fastest) ink else signal
                g.fill(Ellipse2D.Double(x(i) - radius, y(i) - radius, 2 * radius, 2 * radius))
            }
            g.color = muted
            g.drawString("Okr. ${laps.first().number}", left, height - 2)
            if (laps.size > 1) {
                val last = "Okr. ${laps.last().number}"
                g.drawString(last, width - right - g.fontMetrics.stringWidth(last), height - 2)
            }
        } finally { g.dispose() }
    }
}
