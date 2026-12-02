package com.flappedear.vbd.app

import com.flappedear.vbd.iracing.account.AccountStore
import com.flappedear.vbd.iracing.account.IracingAccount
import com.flappedear.vbd.iracing.account.IracingTokens
import com.flappedear.vbd.iracing.account.TokenAnswer
import java.awt.Color
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.Box
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * The driver's iRacing account for iRacing's data API, typed in here and nowhere else (FBBD-523):
 * the client id and secret iRacing issued and the iRacing login. The secret and the password are
 * masked at once and kept only on this PC, encrypted for this Windows user ([AccountStore]); the
 * fields never show them again. "Sprawdź" asks iRacing for a token and says what it answered.
 */
internal class AccountPanel(private val store: AccountStore, private val muted: Color, private val good: Color) :
    JPanel(GridBagLayout()) {
    private val clientId = JTextField(28)
    private val secret = JPasswordField(28)
    private val username = JTextField(28)
    private val password = JPasswordField(28)
    private val status = JLabel(" ").apply { foreground = muted }

    init {
        isOpaque = false
        val c = GridBagConstraints().apply {
            insets = Insets(6, 0, 6, 16)
            anchor = GridBagConstraints.WEST
        }
        listOf<Pair<String, JComponent>>(
            "Client ID" to clientId, "Client secret" to secret, "Login iRacing (e-mail)" to username, "Hasło iRacing" to password,
        ).forEachIndexed { row, (name, field) ->
            add(label(name), c.apply { gridx = 0; gridy = row; weightx = 0.0; fill = GridBagConstraints.NONE })
            add(field, c.apply { gridx = 1; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL })
        }
        val save = JButton("Zapisz").apply { addActionListener { save() } }
        val check = JButton("Sprawdź logowanie").apply { addActionListener { check() } }
        val forget = JButton("Usuń").apply { addActionListener { forget() } }
        add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            add(save)
            add(Box.createHorizontalStrut(8))
            add(check)
            add(Box.createHorizontalStrut(8))
            add(forget)
        }, c.apply { gridx = 1; gridy = 4; insets = Insets(12, 0, 0, 0) })
        add(status, c.apply { gridy = 5; insets = Insets(6, 0, 0, 0) })
        add(label(
            "<html>Client ID i secret wydaje iRacing (oauth.iracing.com, Client Registration).<br>" +
                "Hasło i secret są zapisane tylko zamaskowane i zaszyfrowane dla tego użytkownika Windows.</html>",
        ), c.apply { gridy = 6 })
        show(store.load())
        if (!store.available) {
            listOf(clientId, secret, username, password, save, check, forget).forEach { it.isEnabled = false }
            say("Zapis konta działa tylko w Windows.", muted)
        }
    }

    private fun label(text: String) = JLabel(text).apply {
        foreground = muted
        font = font.deriveFont(Font.PLAIN, 13f)
    }

    /** The kept account in the fields: its id and login, never its secret or password. */
    private fun show(account: IracingAccount?) {
        clientId.text = account?.clientId.orEmpty()
        username.text = account?.username.orEmpty()
        secret.text = ""
        password.text = ""
        secret.toolTipText = if (account != null) "Zapisany; wpisz, żeby zmienić" else null
        password.toolTipText = secret.toolTipText
        if (account != null) say("Konto zapisane: ${account.username}", muted)
    }

    /** The account as typed; a blank secret or password keeps the one already kept. */
    private fun typed(): IracingAccount? {
        val kept = store.load()
        val id = clientId.text.trim()
        val login = username.text.trim()
        val s = String(secret.password)
        val p = String(password.password)
        if (id.isEmpty() || login.isEmpty()) return null
        val maskedSecret = if (s.isNotEmpty()) IracingAccount.mask(s, id) else kept?.takeIf { it.clientId == id }?.maskedSecret
        val maskedPassword = if (p.isNotEmpty()) IracingAccount.mask(p, login) else kept?.takeIf { it.username == login }?.maskedPassword
        if (maskedSecret == null || maskedPassword == null) return null
        return IracingAccount(id, maskedSecret, login, maskedPassword)
    }

    private fun save() {
        val account = typed() ?: return say("Wpisz wszystkie cztery pola.", muted)
        runCatching { store.save(account) }
            .onSuccess { show(account); say("Zapisano.", good) }
            .onFailure { say("Nie zapisano: ${it.message}", muted) }
    }

    private fun check() {
        val account = typed() ?: store.load() ?: return say("Najpierw wpisz i zapisz konto.", muted)
        say("Pytam iRacing…", muted)
        Thread {
            val text = runCatching { IracingTokens.request(account) }.fold(
                { a ->
                    when (a) {
                        is TokenAnswer.Token -> "iRacing przyjął logowanie." to good
                        is TokenAnswer.Refused ->
                            "iRacing odmówił (${a.status}${a.error?.let { e -> ", $e" }.orEmpty()})" +
                                a.description?.let { d -> ": $d" }.orEmpty() to muted
                    }
                },
                { e -> "Brak połączenia z iRacing: ${e.message}" to muted },
            )
            SwingUtilities.invokeLater { say(text.first, text.second) }
        }.apply { isDaemon = true }.start()
    }

    private fun forget() {
        store.delete()
        show(null)
        say("Konto usunięte z tego PC.", muted)
    }

    private fun say(text: String, color: Color) {
        status.text = text
        status.foreground = color
    }
}
