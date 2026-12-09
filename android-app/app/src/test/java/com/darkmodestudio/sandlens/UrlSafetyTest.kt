package com.darkmodestudio.sandlens

import com.darkmodestudio.sandlens.core.security.UrlSafety
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlSafetyTest {
    @Test
    fun blocksLocalAndCleartextUrls() {
        assertFalse(UrlSafety.isSafePublicHttps("http://example.com/a.jpg"))
        assertFalse(UrlSafety.isSafePublicHttps("https://localhost/a.jpg"))
        assertFalse(UrlSafety.isSafePublicHttps("https://127.0.0.1/a.jpg"))
        assertFalse(UrlSafety.isSafePublicHttps("https://192.168.1.1/a.jpg"))
    }

    @Test
    fun allowsPublicHttps() {
        assertTrue(UrlSafety.isSafePublicHttps("https://upload.wikimedia.org/wikipedia/commons/a/a9/Example.jpg"))
    }
}
