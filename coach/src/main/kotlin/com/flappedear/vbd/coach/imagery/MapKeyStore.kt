package com.flappedear.vbd.coach.imagery

import com.flappedear.vbd.iracing.account.AccountStore
import java.io.File

/**
 * The driver's MapTiler key (FBBD-529), typed in the app and kept in [file] only, encrypted for this
 * Windows user ([AccountStore.Dpapi]); nothing is kept where there is no protection.
 */
class MapKeyStore(
    private val file: File,
    private val protect: AccountStore.Protection? = AccountStore.Dpapi.orNull(),
) {
    /** Whether a key can be kept here. */
    val available: Boolean get() = protect != null

    /** The kept key, or null: none kept, no protection, or not readable by this user. */
    fun load(): String? {
        val p = protect ?: return null
        if (!file.isFile) return null
        return runCatching { String(p.open(file.readBytes()), Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** Keeps [key], replacing the one kept. */
    fun save(key: String) {
        val p = checkNotNull(protect) { "no protection for the key file here" }
        require(key.isNotBlank()) { "no key" }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(p.seal(key.trim().toByteArray(Charsets.UTF_8)))
        file.delete()
        check(tmp.renameTo(file)) { "key file not written" }
    }

    /** Forgets the key. */
    fun delete() {
        file.delete()
    }

    companion object {
        /** The key's file in the app's data folder. */
        const val FileName = "maptiler-key.dat"
    }
}
