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
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val analysisGround = Color(0x12171D)
private val tile = Color(0x1C232B)
private val edge = Color(0x333C46)

internal class NavigationIcon(private val page: String) : javax.swing.Icon {
    override fun getIconWidth() = 18
    override fun getIconHeight() = 18
    override fun paintIcon(c: java.awt.Component, graphics: Graphics, x: Int, y: Int) {
        val g = graphics.create() as Graphics2D
        g.translate(x, y)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = if ((c as? JToggleButton)?.isSelected == true) amber else muted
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
    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        if (isSelected) {
            g.color = amber
            g.fillRoundRect(7, height - 3, width - 14, 3, 3, 3)
        }
    }
}.apply {
    putClientProperty("JButton.buttonType", "toolBarButton")
    isContentAreaFilled = false
    font = AppType.body(14, true)
    border = pad(11, 10)
    addChangeListener { foreground = if (isSelected) ink else muted }
    addActionListener { action() }
}

internal open class AnalysisSurface(private val featured: Boolean = false) : JPanel(BorderLayout(0, 10)) {
    init {
        isOpaque = false
        alignmentX = LEFT_ALIGNMENT
        border = pad(16, 18)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = if (featured) GradientPaint(0f, 0f, Color(0x322F28), width.toFloat(), height.toFloat(), Color(0x1C262B)) else tile
        g.fillRoundRect(0, 0, width - 1, height - 1, 16, 16)
        g.color = if (featured) Color(0x514A3A) else edge
        g.drawRoundRect(0, 0, width - 1, height - 1, 16, 16)
        g.dispose()
    }
}

/** FBBD-506: times and their lap-to-lap context share one visual scale. */
internal fun timingOverview(r: SessionReport, openLap: (Int) -> Unit): JComponent {
    val clock = panel(BorderLayout(22, 0))
    val best = r.laps.firstOrNull { it.fastest }
    val heading = JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        add(label("Najlepsze okrążenie", 14, ink, true))
        add(Box.createVerticalStrut(7))
        val time = r.bestLapSeconds?.let(SessionReports::lapTime) ?: "—"
        add(digits(time, 46, amber))
        add(Box.createVerticalStrut(3))
        add(label(best?.let { "Okrążenie ${it.number}" } ?: "Brak zaliczonego czasu", 12, muted))
    }
    clock.add(heading, BorderLayout.WEST)
    clock.add(LapTrend(r.laps, openLap))
    fun metric(name: String, value: String, tip: String) = panel(BorderLayout(0, 3)).apply {
        add(label(name, 12, muted), BorderLayout.NORTH)
        add(digits(value, 24))
        toolTipText = tip
    }
    val metrics = panel(GridLayout(1, 3, 12, 0)).apply {
        border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, edge), BorderFactory.createEmptyBorder(11, 0, 0, 0))
        add(metric("Teoretyczne", r.theoreticalBestSeconds?.let(SessionReports::lapTime) ?: "—", "Suma najlepszych odcinków tej sesji"))
        add(metric("Typowe", r.typicalLapSeconds?.let(SessionReports::lapTime) ?: "—", "Mediana czasów. Rozrzut: ${r.lapSpreadSeconds?.let(SessionReports::seconds) ?: "—"}"))
        add(metric("Zaliczone okrążenia", "${r.laps.count { it.counts }} / ${r.laps.size}", "Zaliczone spośród wszystkich zmierzonych okrążeń"))
    }
    return AnalysisSurface(true).apply {
        add(clock)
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
            g.color = mint
            g.stroke = BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(path)
            for (i in valid) {
                val highlighted = laps[i].fastest || i == hover
                val radius = if (highlighted) 4.5 else min(2.5, max(1.0, (width - right).toDouble() / laps.size / 4))
                g.color = if (laps[i].fastest) amber else mint
                if (highlighted) {
                    g.color = Color(g.color.red, g.color.green, g.color.blue, 50)
                    g.fill(Ellipse2D.Double(x(i) - 8.0, y(i) - 8.0, 16.0, 16.0))
                }
                g.color = if (laps[i].fastest) amber else mint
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
