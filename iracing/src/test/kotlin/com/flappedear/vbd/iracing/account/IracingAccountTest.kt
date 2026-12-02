package com.flappedear.vbd.iracing.account

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IracingAccountTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `masking is iRacing's own - the example of its token endpoint page`() {
        // oauth.iracing.com/oauth2/book/token_endpoint.html, read 2 Dec 2026.
        assertEquals(
            "KIhAi2ynNPWvJsebdluGaBaPTRaUACqTPDCfyUuv46Y=",
            IracingAccount.mask("Anagram-tactics-FOOTING-OPACITY-SHONE-keenly", " John.West@iracing.com "),
        )
    }

    @Test
    fun `the request has the masked secret and password, percent-encoded, never as typed`() {
        val account = IracingAccount.of("my-client", "s3cret", "john.west@iracing.com", "hunter2")
        val body = IracingTokens.requestBody(account)
        assertTrue(body.startsWith("grant_type=password_limited&client_id=my-client&"), body)
        assertTrue("username=john.west%40iracing.com" in body, body)
        assertFalse("s3cret" in body || "hunter2" in body, body)
        assertTrue("password=" + java.net.URLEncoder.encode(account.maskedPassword, Charsets.UTF_8) in body)
        assertFalse("hunter2" in account.toString() || account.maskedPassword in account.toString())
    }

    @Test
    fun `answers - a token or iRacing's refusal`() {
        val ok = IracingTokens.answer(200, """{"access_token":"abc.def","token_type":"Bearer","expires_in":600}""")
        assertEquals(TokenAnswer.Token("abc.def", 600), ok)
        assertFalse("abc.def" in ok.toString(), "the token is never printed")
        val refused = IracingTokens.answer(400, """{"error":"unauthorized_client","error_description":"rate limited"}""")
        assertEquals(TokenAnswer.Refused(400, "unauthorized_client", "rate limited"), refused)
    }

    /** Reverses the bytes: stands in for DPAPI off Windows. */
    private object Reverse : AccountStore.Protection {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    @Test
    fun `the account is kept sealed and read back - nothing kept without protection`() {
        val file = File(dir, "iracing-account")
        val account = IracingAccount.of("my-client", "s3cret", "john.west@iracing.com", "hunter2")
        AccountStore(file, Reverse).save(account)
        assertFalse("john.west" in file.readText(), "sealed on disk")
        assertEquals(account, AccountStore(file, Reverse).load())
        val none = AccountStore(file, protect = null)
        assertFalse(none.available)
        assertNull(none.load())
        AccountStore(file, Reverse).delete()
        assertNull(AccountStore(file, Reverse).load())
    }
}
