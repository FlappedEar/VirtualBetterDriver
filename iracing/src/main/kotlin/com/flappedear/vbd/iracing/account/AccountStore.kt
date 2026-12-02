package com.flappedear.vbd.iracing.account

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.util.Properties

/**
 * Keeps the driver's [IracingAccount] in [file] (FBBD-523), encrypted with [protect]: on Windows
 * the user's DPAPI key ([Dpapi]), so only this Windows user on this PC can read it. Nothing is kept
 * where there is no protection.
 */
class AccountStore(private val file: File, private val protect: Protection? = Dpapi.orNull()) {
    /** Encrypts and decrypts the account file's bytes. */
    interface Protection {
        fun seal(plain: ByteArray): ByteArray
        fun open(sealed: ByteArray): ByteArray
    }

    /** Whether an account can be kept here. */
    val available: Boolean get() = protect != null

    /** The kept account, or null: none kept, no protection, or not readable by this user. */
    fun load(): IracingAccount? {
        val p = protect ?: return null
        if (!file.isFile) return null
        return runCatching {
            val props = Properties()
            props.load(p.open(file.readBytes()).inputStream().reader(Charsets.UTF_8))
            IracingAccount(
                props.getProperty("clientId"), props.getProperty("maskedSecret"),
                props.getProperty("username"), props.getProperty("maskedPassword"),
            )
        }.getOrNull()
    }

    /** Keeps [account], replacing the one kept. */
    fun save(account: IracingAccount) {
        val p = checkNotNull(protect) { "no protection for the account file here" }
        val props = Properties().apply {
            setProperty("clientId", account.clientId)
            setProperty("maskedSecret", account.maskedSecret)
            setProperty("username", account.username)
            setProperty("maskedPassword", account.maskedPassword)
        }
        val text = java.io.StringWriter().also { props.store(it, null) }.toString()
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(p.seal(text.toByteArray(Charsets.UTF_8)))
        file.delete()
        check(tmp.renameTo(file)) { "account file not written" }
    }

    /** Forgets the account. */
    fun delete() {
        file.delete()
    }

    /** Windows' DPAPI for the current user. */
    object Dpapi : Protection {
        override fun seal(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)
        override fun open(sealed: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(sealed)

        /** DPAPI on Windows, else null. */
        fun orNull(): Protection? = if (Platform.isWindows()) this else null
    }
}
