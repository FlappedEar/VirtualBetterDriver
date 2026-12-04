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
internal fun text(value: String, size: Int, color: Color = ink, bold: Boolean = false): JTextArea = object : JTextArea(value) {
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val reflow = lineWrap && width > 0 && width != this.width
        super.setBounds(x, y, width, height)
        if (reflow) javax.swing.SwingUtilities.invokeLater { revalidate() }
    }

    // Updating read-only prose must not scroll an enclosing analysis page to its caret.
    override fun scrollRectToVisible(rect: java.awt.Rectangle) {
        if (isFocusOwner) super.scrollRectToVisible(rect)
    }
}.apply {
    isEditable = false
    isFocusable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    font = AppType.body(size, bold)
    (caret as? javax.swing.text.DefaultCaret)?.updatePolicy = javax.swing.text.DefaultCaret.NEVER_UPDATE
    foreground = color
    border = null
    alignmentX = Component.LEFT_ALIGNMENT
}

/** Common panel treatment across the review and the distance-aligned telemetry. */
internal class Card(caption: String, accent: Color, body: JComponent) : AnalysisSurface() {
    init {
        add(label(caption, 17, if (accent == rule) ink else accent, true), BorderLayout.NORTH)
        add(body)
    }
}

private fun column(): JPanel = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
}

/** Signed seconds, "+0.412 s" behind, "−0.120 s" ahead, with a real minus sign. */
private fun delta(seconds: Double) = String.format(Locale.ROOT, "%+.3f s", seconds).replace('-', '−')

/** The page grows with its cards and scrolls only up and down. */
internal class Page : JPanel(), Scrollable {
    init {
        isOpaque = true
        background = analysisGround
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = pad(14, 20)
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
internal class AnalysisPanel(
    private val onSessions: () -> Unit,
    private val onExport: (id: String, track: String?) -> Unit,
) : JPanel(BorderLayout()) {
    private val page = Page()
    private var reviewed: ReviewedReport? = null
    private val cards = java.awt.CardLayout()
    private val body = JPanel(cards).apply { background = ground }
    private val summaryTab = analysisTab("Przegląd") { showTab(Summary) }
    private val lapsTab = analysisTab("Telemetria") { showTab(Laps) }
    private val cornerTab = analysisTab("Zakręty") { showTab(Corners) }
    private val coachTab = analysisTab("Raport coacha") { showTab(Coach) }
    private val sessionHeader = panel(BorderLayout())
    private val tabs = panel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
        border = pad(0, 0)
        val group = javax.swing.ButtonGroup()
        for (button in listOf(summaryTab, cornerTab, lapsTab, coachTab)) {
            group.add(button)
            add(button)
        }
        add(Box.createHorizontalStrut(6))
        add(JButton("Eksportuj VBO").apply {
            toolTipText = "Zapisz sesję jako plik VBO"
            addActionListener { reviewed?.report?.let { onExport(it.id, it.track) } }
        })
    }
    private val summaryScroll = scroll(page)
    private var coachPage: JScrollPane? = null
    private var study: LapStudyPanel? = null

    init {
        background = analysisGround
        add(panel(BorderLayout()).apply {
            border = BorderFactory.createMatteBorder(0, 0, 1, 0, rule)
            add(sessionHeader)
            add(panel(java.awt.GridBagLayout()).apply {
                border = javax.swing.BorderFactory.createEmptyBorder(0, 4, 0, 20)
                add(tabs)
            }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        body.add(summaryScroll, Summary)
        add(body)
        message("Wybierz zapisaną sesję, aby przejrzeć czasy i porównać okrążenia.")
    }

    private fun scroll(content: JComponent) = JScrollPane(content).apply {
        border = null
        viewport.background = analysisGround
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBar.unitIncrement = 24
    }

    /**
     * Shows tab [key]: the summary, or two laps on the map and by distance (FBBD-527), built when first
     * opened, since it analyses the session again.
     */
    private fun showTab(key: String) {
        val r = reviewed
        if ((key == Laps || key == Corners) && r != null) {
            val view = study ?: LapStudyPanel(r) { focused ->
                cornerTab.isSelected = focused
                lapsTab.isSelected = !focused
            }.also { study = it; body.add(it, Laps) }
            view.setCornerMode(key == Corners)
        }
        if (key == Coach && r != null && coachPage == null) {
            coachPage = scroll(coachReport(r.report)).also { body.add(it, Coach) }
        }
        coachTab.isSelected = key == Coach
        summaryTab.isSelected = key == Summary
        lapsTab.isSelected = key == Laps
        cornerTab.isSelected = key == Corners
        cards.show(body, if (key == Corners) Laps else key)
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
        sessionHeader.removeAll()
        sessionHeader.add(label("Analiza sesji", 26, ink, true).apply { border = pad(20, 24) })
        page.add(Card("Analiza przejazdu", rule, column().apply {
            add(text(text, 14, muted))
            add(Box.createVerticalStrut(12))
            add(JButton("Wybierz sesję").apply { addActionListener { onSessions() } })
        }))
        revalidate()
        repaint()
        page.revalidate()
        page.repaint()
    }

    private fun reset(r: ReviewedReport?) {
        reviewed = r
        coachPage?.let(body::remove)
        coachPage = null
        study?.let(body::remove)
        study = null
        showTab(Summary)
    }

    fun show(r: ReviewedReport) {
        reset(r)
        val report = r.report
        tabs.isVisible = true
        lapsTab.isEnabled = report.laps.isNotEmpty()
        cornerTab.isEnabled = lapsTab.isEnabled
        sessionHeader.removeAll()
        sessionHeader.add(header(report))
        page.removeAll()
        report.note?.let {
            page.add(text(it, 14, muted))
            page.add(Box.createVerticalStrut(12))
        }
        page.add(timingOverview(report, ::openLap))
        page.add(Box.createVerticalStrut(14))
        val findings = column().apply {
            add(Card("Plan na kolejny przejazd", signal, nextSteps(report)))
            add(Box.createVerticalStrut(10))
            add(Card("Co poszło dobrze", mint, lines(report.good, "Brak wyraźnych plusów w tej sesji")))
            add(Box.createVerticalStrut(10))
            add(Card("Gdzie uciekł czas", coral, lines(report.bad, "Brak wyraźnych strat w tej sesji")))
        }
        page.add(panel(BorderLayout(12, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            add(findings)
            if (report.laps.isNotEmpty()) add(panel(BorderLayout()).apply {
                add(lapsCard(report.laps), BorderLayout.NORTH)
            }, BorderLayout.EAST)
        })
        page.revalidate()
        page.repaint()
        sessionHeader.revalidate()
        sessionHeader.repaint()
        javax.swing.SwingUtilities.invokeLater { if (reviewed === r) summaryScroll.viewport.viewPosition = java.awt.Point() }
    }

    private fun coachReport(report: SessionReport) = Page().apply {
        report.lessons?.let { l ->
            if (l.summary.isNotEmpty()) {
                add(Card("Bilans sesji", rule, lines(l.summary, "")))
                add(Box.createVerticalStrut(12))
            }
            if (l.lessons.isNotEmpty()) {
                add(Card("Cele na następną jazdę", amber, lines(l.lessons, "")))
                add(Box.createVerticalStrut(12))
            }
            if (l.corners.isNotEmpty()) {
                add(Card("Przejazdy przez zakręt", rule, cornerReview(l)))
                add(Box.createVerticalStrut(12))
            }
        }
        add(Card("Wskazówki podczas sesji", rule, cues(report)))
    }

    private fun header(report: SessionReport) = panel(BorderLayout(16, 0)).apply {
        border = BorderFactory.createEmptyBorder(12, 22, 12, 4)
        add(column().apply {
            add(label(report.track ?: "Sesja bez toru", 29, ink, true).apply {
                font = AppType.heading(29)
                toolTipText = report.track
            })
            add(label(listOfNotNull(report.car?.takeIf(String::isNotBlank),
                SessionReports.sessionLabel(report.startUtcMillis)).joinToString("   ·   "), 12, muted))
        })
    }

    private fun lines(items: List<String>, empty: String) = column().apply {
        if (items.isEmpty()) add(text(empty, 13, muted))
        items.forEach {
            add(clickable(text(it, 13), cornerIn(it)))
            add(Box.createVerticalStrut(6))
        }
    }

    /**
     * [body], opening [corner]'s close-up on the Okrążenia tab when clicked (FBBD-527, Arek: "żeby sobie
     * podejrzeć to, co podpowiada"); [body] alone when the line names no corner.
     */
    private fun clickable(body: JComponent, corner: String?): JComponent {
        if (corner == null || reviewed?.report?.laps.isNullOrEmpty()) return body
        val jump = object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (javax.swing.SwingUtilities.isLeftMouseButton(e)) openCorner(corner)
            }
        }
        fun bind(component: JComponent) {
            component.cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
            component.toolTipText = "Przeanalizuj $corner"
            component.addMouseListener(jump)
            if (component is JPanel) component.components.filterIsInstance<JComponent>().forEach(::bind)
        }
        bind(body)
        val action = JButton("Zobacz").apply {
            putClientProperty("JButton.buttonType", "borderless")
            foreground = signal
            font = AppType.body(12, true)
            toolTipText = "Pokaż $corner na mapie i wykresach"
            accessibleContext.accessibleName = toolTipText
            addActionListener { openCorner(corner) }
        }
        return panel(BorderLayout(8, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            add(body)
            add(panel(BorderLayout()).apply { add(action, BorderLayout.NORTH) }, BorderLayout.EAST)
        }
    }

    /** Opens [corner] (its Polish name, "Zakręt 3") in close-up on the Okrążenia tab. */
    private fun openCorner(corner: String) {
        showTab(Corners)
        study?.showCorner(corner)
    }

    private fun nextSteps(report: SessionReport) = column().apply {
        if (report.next.isEmpty() && !report.lessons?.lessons.isNullOrEmpty()) {
            report.lessons?.lessons?.forEach { lesson ->
                add(clickable(text(lesson, 14, ink, true), cornerIn(lesson)))
                add(Box.createVerticalStrut(6))
            }
        } else if (report.next.isEmpty()) {
            add(text("Za mało równych okrążeń, żeby wskazać zakręt. Przejedź kilka okrążeń więcej.", 13, muted))
        }
        report.next.sortedByDescending { it.primary }.forEachIndexed { index, n ->
            if (index > 0) add(Box.createVerticalStrut(9))
            val content = panel(BorderLayout(12, 0)).apply {
                alignmentX = LEFT_ALIGNMENT
                border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 3, 0, 0,
                    if (n.primary) signal else rule), pad(3, 12))
                add(panel(BorderLayout(0, 1)).apply {
                    add(label(n.name, 22, ink, true).apply { font = AppType.heading(23) }, BorderLayout.NORTH)
                    add(text(n.what, 14))
                })
                n.time?.let { time ->
                    val value = time.removePrefix("do zyskania ")
                    add(panel(BorderLayout()).apply {
                        if (value != time) add(label("Do zyskania", 11, muted), BorderLayout.NORTH)
                        add(label(value, 16, if (n.primary) signal else ink, true).apply {
                            font = if (value.firstOrNull()?.isDigit() == true) AppType.figure(24) else AppType.body(13, true)
                        })
                    }, BorderLayout.EAST)
                }
            }
            add(clickable(content, cornerIn(n.name) ?: cornerIn(n.what)))
        }
    }

    /**
     * What to take away from the drive (FBBD-531): the drive in a few lines, at most three things for the
     * next one, then each corner with something to say: what went wrong first, what the coach said and
     * what the pass after it did, whether it came back, the fastest pass, the lesson.
     */
    private fun cornerReview(l: DriveLessons): JComponent {
        val picker = javax.swing.JComboBox(l.corners.map { it.name }.toTypedArray())
        val details = column()
        fun select() {
            val c = l.corners[picker.selectedIndex]
            details.removeAll()
            details.add(storyLine("Problem", c.problem, if (c.troubled) coral else muted))
            c.cues.forEach { details.add(storyLine("Coach", it, ink)) }
            c.after?.let { details.add(storyLine("Po wskazówce", it, ink)) }
            details.add(storyLine("Najszybszy", c.fastest.removePrefix("Najszybszy przejazd: "), ink))
            details.add(storyLine("Wniosek", c.lesson.substringAfter(": "), amber))
            details.revalidate()
            details.repaint()
        }
        picker.accessibleContext.accessibleName = "Analizowany zakręt"
        picker.addActionListener { select() }
        select()
        return panel(BorderLayout(0, 10)).apply {
            add(panel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                add(picker)
                if (!reviewed?.report?.laps.isNullOrEmpty()) {
                    add(Box.createHorizontalStrut(8))
                    add(JButton("Analizuj zakręt").apply {
                        addActionListener { openCorner(l.corners[picker.selectedIndex].name) }
                    })
                }
            }, BorderLayout.NORTH)
            add(details)
        }
    }

    /** One line of a corner's story: its [caption] on the left, as the cue list shows the lap. */
    private fun storyLine(caption: String, value: String, color: Color) = panel(BorderLayout(10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        border = pad(2, 0)
        add(label(caption, 12, muted).apply { preferredSize = Dimension(96, preferredSize.height) }, BorderLayout.WEST)
        add(text(value, 13, color))
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }

    /** The laps and their times; a click opens the lap on the map and the charts against the best one. */
    private fun lapsCard(laps: List<ReviewLap>): JComponent {
        val model = DefaultListModel<ReviewLap>().apply { laps.forEach(::addElement) }
        val list = JList(model).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            background = Color(0x1C232B)
            fixedCellHeight = 32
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
        list.inputMap.put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "open")
        list.actionMap.put("open", object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) {
                if (list.selectedIndex >= 0) openLap(list.selectedIndex)
            }
        })
        return Card("Okrążenia", rule, panel(BorderLayout(0, 6)).apply {
            add(JScrollPane(list).apply {
                border = null
                preferredSize = Dimension(240, 32 * laps.size.coerceIn(2, 8))
            })
            add(label("Wybierz okrążenie do porównania", 11, muted), BorderLayout.SOUTH)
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
                value.fastest -> signal
                !value.counts -> muted
                else -> ink
            }
            change.foreground = if (value.fastest) signal else muted
            change.text = when {
                value.fastest -> "najlepsze"
                !value.counts -> "nie liczy się"
                else -> delta(value.deltaSeconds)
            }
            row.isOpaque = true
            row.background = if (selected) rule else if (index % 2 == 0) Color(0x232C34) else Color(0x1C232B)
            return row
        }
    }

    private companion object {
        const val Summary = "summary"
        const val Corners = "corners"
        const val Laps = "laps"
        const val Coach = "coach"

        private val CornerName = Regex("""Zakręt(?:y)? \d+(?:–\d+)?""")

        /** The first corner a line of the summary names, as [SessionReports.polishName] writes it. */
        fun cornerIn(text: String): String? = CornerName.find(text)?.value
    }

    private fun cues(report: SessionReport): JComponent {
        val rows = column()
        val numbers = report.cues.map { it.lap }.distinct().sorted()
        val picker = javax.swing.JComboBox((listOf("Wszystkie okrążenia") + numbers.map { "Okrążenie $it" }).toTypedArray())
        picker.accessibleContext.accessibleName = "Filtr wskazówek"
        fun filter() {
            val lap = numbers.getOrNull(picker.selectedIndex - 1)
            rows.removeAll()
            report.cues.filter { lap == null || lap == it.lap }.forEach { rows.add(cueRow(it)) }
            rows.revalidate()
            rows.repaint()
        }
        filter()
        picker.addActionListener { filter() }
        return panel(BorderLayout(0, 10)).apply {
            add(panel(BorderLayout(10, 0)).apply {
                add(text(report.cueSummary, 14, ink, true))
                if (numbers.size > 1) add(picker, BorderLayout.EAST)
            }, BorderLayout.NORTH)
            add(rows)
        }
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
