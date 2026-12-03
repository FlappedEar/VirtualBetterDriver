package com.flappedear.vbd.app

import com.flappedear.betterdriver.analysis.review.ReviewLap
import com.flappedear.vbd.coach.DriveLessons
import com.flappedear.vbd.coach.ReviewedReport
import com.flappedear.vbd.coach.SaidCue
import com.flappedear.vbd.coach.SessionReport
import com.flappedear.vbd.coach.SessionReports
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.Scrollable
import javax.swing.SwingConstants

/** Wrapped text in the driving view's type, for sentences that do not fit one line. */
internal fun text(value: String, size: Int, color: Color = ink, bold: Boolean = false) = JTextArea(value).apply {
    isEditable = false
    isFocusable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size)
    foreground = color
    border = null
    alignmentX = Component.LEFT_ALIGNMENT
}

/** A rounded card on the surface colour with an accent bar on the left, as the driving view's cue card. */
internal class Card(caption: String, private val accent: Color, body: JComponent) : JPanel(BorderLayout(0, 8)) {
    init {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(12, 16, 14, 14)
        add(label(caption, 10, muted, true), BorderLayout.NORTH)
        add(body)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = surface
        g.fillRoundRect(0, 0, width, height, 12, 12)
        g.color = accent
        g.fillRoundRect(0, 13, 3, (height - 26).coerceAtLeast(0), 3, 3)
        g.dispose()
    }
}

private fun column(): JPanel = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
}

private fun stat(name: String, value: String, color: Color = ink, hint: String? = null) =
    Card(name, rule, digits(value, 26, color)).apply { toolTipText = hint }

/** Signed seconds, "+0.412 s" behind, "−0.120 s" ahead, with a real minus sign. */
private fun delta(seconds: Double) = String.format(Locale.ROOT, "%+.3f s", seconds).replace('-', '−')

/** The page grows with its cards and scrolls only up and down. */
internal class Page : JPanel(), Scrollable {
    init {
        isOpaque = true
        background = ground
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = pad(26, 30)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: java.awt.Rectangle, o: Int, d: Int) = 24
    override fun getScrollableBlockIncrement(r: java.awt.Rectangle, o: Int, d: Int) = r.height - 48
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
}

/**
 * After a session (FBBD-506): what went well, what did not, what to work on next time, what came of the
 * coach's cues, the laps and any lap against the best one. The numbers are BetterDriver's own analysis
 * ([SessionReports]); this only shows them, in the driving view's look.
 */
internal class AnalysisPanel(private val onExport: (id: String, track: String?) -> Unit) : JPanel(BorderLayout()) {
    private val page = Page()
    private var reviewed: ReviewedReport? = null
    private val cards = java.awt.CardLayout()
    private val body = JPanel(cards).apply { background = ground }
    private val summaryTab = tab("Podsumowanie") { showTab(Summary) }
    private val lapsTab = tab("Okrążenia: mapa i wykresy") { showTab(Laps) }
    private val tabs = panel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        border = BorderFactory.createEmptyBorder(14, 26, 0, 30)
        add(summaryTab)
        add(Box.createHorizontalStrut(6))
        add(lapsTab)
        javax.swing.ButtonGroup().apply {
            add(summaryTab)
            add(lapsTab)
        }
    }
    private var study: LapStudyPanel? = null

    init {
        background = ground
        add(tabs, BorderLayout.NORTH)
        body.add(JScrollPane(page).apply {
            border = null
            viewport.background = ground
            verticalScrollBar.unitIncrement = 24
        }, Summary)
        add(body)
        message("Wybierz sesję na ekranie Sesje albo dokończ jazdę: tu pojawi się jej analiza.")
    }

    private fun tab(name: String, action: () -> Unit) = javax.swing.JToggleButton(name).apply {
        font = font.deriveFont(13f)
        putClientProperty("JButton.buttonType", "borderless")
        addActionListener { action() }
    }

    /**
     * Shows tab [key]: the summary, or two laps on the map and by distance (FBBD-527), built when first
     * opened, since it analyses the session again.
     */
    private fun showTab(key: String) {
        val r = reviewed
        if (key == Laps && r != null && study == null) {
            study = LapStudyPanel(r).also { body.add(it, Laps) }
        }
        summaryTab.isSelected = key == Summary
        lapsTab.isSelected = key == Laps
        cards.show(body, key)
    }

    /** Opens lap [index] (as [SessionReport.laps]) on the Okrążenia tab. */
    private fun openLap(index: Int) {
        showTab(Laps)
        study?.select(index)
    }

    /** Shows [text] alone, e.g. while a session is analysed. */
    fun message(text: String) {
        reset(null)
        tabs.isVisible = false
        page.removeAll()
        page.add(label("Analiza sesji", 24, ink, true).apply { alignmentX = LEFT_ALIGNMENT })
        page.add(Box.createVerticalStrut(14))
        page.add(text(text, 14, muted))
        page.add(Box.createVerticalGlue())
        page.revalidate()
        page.repaint()
    }

    private fun reset(r: ReviewedReport?) {
        reviewed = r
        study?.let(body::remove)
        study = null
        showTab(Summary)
    }

    fun show(r: ReviewedReport) {
        reset(r)
        val report = r.report
        tabs.isVisible = report.laps.isNotEmpty()
        page.removeAll()
        page.add(header(report))
        page.add(Box.createVerticalStrut(14))
        report.note?.let {
            page.add(text(it, 14, muted))
            page.add(Box.createVerticalStrut(14))
        }
        page.add(stats(report))
        page.add(Box.createVerticalStrut(10))
        page.add(panel(GridLayout(1, 2, 10, 0)).apply {
            add(Card("CO POSZŁO DOBRZE", mint, lines(report.good, "Brak wyraźnych plusów w tej sesji")))
            add(Card("CO POSZŁO ŹLE", coral, lines(report.bad, "Brak wyraźnych strat w tej sesji")))
            alignmentX = LEFT_ALIGNMENT
        })
        page.add(Box.createVerticalStrut(10))
        report.lessons?.let {
            page.add(Card("WNIOSKI Z JAZDY", amber, lessons(it)).apply { alignmentX = LEFT_ALIGNMENT })
            page.add(Box.createVerticalStrut(10))
        }
        page.add(panel(BorderLayout(10, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            add(Card("NASTĘPNYM RAZEM", amber, nextSteps(report)))
            if (report.laps.isNotEmpty()) add(lapsCard(report.laps), BorderLayout.EAST)
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
        })
        page.add(Box.createVerticalStrut(10))
        page.add(Card("WSKAZÓWKI COACHA", rule, cues(report)).apply { alignmentX = LEFT_ALIGNMENT })
        page.revalidate()
        page.repaint()
    }

    private fun header(report: SessionReport) = panel(BorderLayout(12, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        add(column().apply {
            add(label(report.track ?: "Sesja bez toru", 24, ink, true))
            add(Box.createVerticalStrut(4))
            add(label(listOfNotNull(report.car, SessionReports.sessionLabel(report.startUtcMillis)).joinToString(" · "), 13, muted))
        })
        add(panel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
            add(JButton("Eksportuj VBO").apply {
                toolTipText = "Zapisz sesję jako plik VBO do importu w BetterDriverze"
                addActionListener { onExport(report.id, report.track) }
            })
        }, BorderLayout.EAST)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun stats(report: SessionReport) = panel(GridLayout(1, 4, 10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        fun t(s: Double?) = s?.let(SessionReports::lapTime) ?: lapTime(null)
        add(stat("NAJLEPSZE", t(report.bestLapSeconds), amber))
        add(stat("TEORETYCZNE", t(report.theoreticalBestSeconds), ink, "Suma Twoich najlepszych zakrętów i prostych z tej sesji"))
        add(stat("TYPOWE", t(report.typicalLapSeconds), ink,
            report.lapSpreadSeconds?.let { "Mediana okrążeń; rozrzut ${SessionReports.seconds(it)}" } ?: "Mediana okrążeń (od 3 okrążeń)"))
        add(stat("OKRĄŻENIA", report.laps.count { it.counts }.toString()))
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun lines(items: List<String>, empty: String) = column().apply {
        if (items.isEmpty()) add(text(empty, 13, muted))
        items.forEach {
            add(clickable(text("•  $it", 13), cornerIn(it)))
            add(Box.createVerticalStrut(6))
        }
    }

    /**
     * [body], opening [corner]'s close-up on the Okrążenia tab when clicked (FBBD-527, Arek: "żeby sobie
     * podejrzeć to, co podpowiada"); [body] alone when the line names no corner.
     */
    private fun clickable(body: JComponent, corner: String?): JComponent {
        if (corner == null || reviewed?.report?.laps.isNullOrEmpty()) return body
        val more = label("Pokaż ›", 12, amber, true)
        val row = panel(BorderLayout(10, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            add(body)
            add(panel(BorderLayout()).apply { add(more, BorderLayout.NORTH) }, BorderLayout.EAST)
            toolTipText = "Pokaż $corner na mapie i wykresach"
        }
        val open = object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) = openCorner(corner)
            override fun mouseEntered(e: java.awt.event.MouseEvent) {
                more.foreground = ink
            }
            override fun mouseExited(e: java.awt.event.MouseEvent) {
                more.foreground = amber
            }
        }
        for (c in listOf(row, body, more)) {
            c.cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
            c.addMouseListener(open)
        }
        return row
    }

    /** Opens [corner] (its Polish name, "Zakręt 3") in close-up on the Okrążenia tab. */
    private fun openCorner(corner: String) {
        showTab(Laps)
        study?.showCorner(corner)
    }

    private fun nextSteps(report: SessionReport) = column().apply {
        if (report.next.isEmpty()) {
            add(text("Za mało równych okrążeń, żeby wskazać zakręt. Przejedź kilka okrążeń więcej.", 13, muted))
        }
        report.next.forEach { n ->
            add(panel(BorderLayout(10, 0)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(label(n.name + if (n.primary) "  ·  NAJWAŻNIEJSZE" else "", 15, if (n.primary) amber else ink, true))
                n.time?.let { add(label(it, 12, muted), BorderLayout.EAST) }
                maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
            })
            add(Box.createVerticalStrut(3))
            add(clickable(text(n.what, 13), cornerIn(n.name) ?: cornerIn(n.what)))
            add(Box.createVerticalStrut(10))
        }
    }

    /**
     * What to take away from the drive (FBBD-531): the drive in a few lines, at most three things for the
     * next one, then each corner with something to say: what went wrong first, what the coach said and
     * what the pass after it did, whether it came back, the fastest pass, the lesson.
     */
    private fun lessons(l: DriveLessons) = column().apply {
        l.summary.forEach {
            add(text(it, 13, muted))
            add(Box.createVerticalStrut(4))
        }
        if (l.lessons.isNotEmpty()) {
            add(Box.createVerticalStrut(8))
            add(label("NA NASTĘPNĄ JAZDĘ", 10, muted, true).apply { alignmentX = LEFT_ALIGNMENT })
            add(Box.createVerticalStrut(6))
            l.lessons.forEachIndexed { i, it ->
                add(clickable(text("${i + 1}.  $it", 14, ink, true), cornerIn(it)))
                add(Box.createVerticalStrut(6))
            }
        }
        l.corners.forEach { c ->
            add(Box.createVerticalStrut(10))
            add(clickable(label(c.name, 15, ink, true).apply { alignmentX = LEFT_ALIGNMENT }, cornerIn(c.name)))
            add(Box.createVerticalStrut(4))
            add(storyLine("Problem", c.problem, if (c.troubled) coral else muted))
            c.cues.forEach { add(storyLine("Coach", it, ink)) }
            c.after?.let { add(storyLine("Co dalej", it, ink)) }
            add(storyLine("Najszybszy", c.fastest.removePrefix("Najszybszy przejazd: "), ink))
            add(storyLine("Wniosek", c.lesson.substringAfter(": "), amber))
        }
    }

    /** One line of a corner's story: its [caption] on the left, as the cue list shows the lap. */
    private fun storyLine(caption: String, value: String, color: Color) = panel(BorderLayout(10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        border = pad(2, 0)
        add(label(caption, 12, muted).apply { preferredSize = Dimension(84, preferredSize.height) }, BorderLayout.WEST)
        add(text(value, 13, color))
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }

    /** The laps and their times; a click opens the lap on the map and the charts against the best one. */
    private fun lapsCard(laps: List<ReviewLap>): JComponent {
        val model = DefaultListModel<ReviewLap>().apply { laps.forEach(::addElement) }
        val list = JList(model).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            background = surface
            visibleRowCount = laps.size.coerceIn(3, 10)
            cellRenderer = LapRenderer()
            toolTipText = "Kliknij okrążenie, by zobaczyć je na mapie i wykresach względem najlepszego"
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mouseClicked(e: java.awt.event.MouseEvent) {
                    val i = locationToIndex(e.point)
                    if (i >= 0 && getCellBounds(i, i)?.contains(e.point) == true) openLap(i)
                }
            })
        }
        return Card("OKRĄŻENIA", rule, panel(BorderLayout(0, 6)).apply {
            add(JScrollPane(list).apply {
                border = null
                preferredSize = Dimension(250, 220)
            })
            add(label("Kliknij, by porównać na mapie i wykresach", 11, muted), BorderLayout.SOUTH)
        })
    }

    private class LapRenderer : ListCellRenderer<ReviewLap> {
        private val number = label("", 13, muted, true)
        private val time = digits("", 14)
        private val change = digits("", 12, muted)
        private val row = panel(BorderLayout(10, 0)).apply {
            border = pad(5, 8)
            add(number, BorderLayout.WEST)
            add(time)
            add(change, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(
            list: JList<out ReviewLap>, value: ReviewLap, index: Int, selected: Boolean, focus: Boolean,
        ): Component {
            number.text = "${value.number}."
            number.preferredSize = Dimension(30, number.preferredSize.height)
            time.text = SessionReports.lapTime(value.seconds)
            time.foreground = when {
                value.fastest -> amber
                !value.counts -> muted
                else -> ink
            }
            change.text = when {
                value.fastest -> "najlepsze"
                !value.counts -> "nie liczy się"
                else -> delta(value.deltaSeconds)
            }
            row.isOpaque = selected
            row.background = rule
            return row
        }
    }

    private companion object {
        const val Summary = "summary"
        const val Laps = "laps"

        private val CornerName = Regex("""Zakręt(?:y)? \d+(?:–\d+)?""")

        /** The first corner a line of the summary names, as [SessionReports.polishName] writes it. */
        fun cornerIn(text: String): String? = CornerName.find(text)?.value
    }

    private fun cues(report: SessionReport) = column().apply {
        add(label(report.cueSummary, 14, ink, true))
        add(Box.createVerticalStrut(8))
        report.cues.forEach { add(cueRow(it)) }
    }

    private fun cueRow(c: SaidCue) = panel(BorderLayout(10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        border = pad(3, 0)
        add(label("okr. ${c.lap}", 12, muted).apply { preferredSize = Dimension(52, preferredSize.height) }, BorderLayout.WEST)
        add(text(c.text, 13))
        // Whether the cue was done, and the corner's time apart from it (FBBD-530).
        val color = when (c.improved) {
            true -> mint
            false -> coral
            null -> muted
        }
        if (c.verdict.isNotEmpty()) {
            add(label(c.verdict, 12, color, true).apply { horizontalAlignment = SwingConstants.RIGHT }, BorderLayout.EAST)
        }
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }
}
