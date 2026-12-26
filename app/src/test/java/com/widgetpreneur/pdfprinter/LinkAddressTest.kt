package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkAddressTest {
    @Test fun websitesEmailsAndCallsOpen() {
        for (address in listOf("https://example.org/a?b=c:d", "http://example.org", "mailto:info@example.org?subject=Hi", "tel:+493012345"))
            assertEquals(address, linkAddress(address))
        assertEquals("https://example.org/Path", linkAddress(" HTTPS://example.org/Path\n"))
        assertEquals("https://www.example.org:8080/a", linkAddress("www.example.org:8080/a"))
    }

    @Test fun everythingElseIsLeftAlone() {
        for (address in listOf("", "https:", "https://", "tel:", "file:///sdcard/x.pdf", "content://media/1", "intent://x#Intent;end", "javascript:alert(1)",
            "market://details?id=x", "report.pdf", "example", "https://exa\u0000mple.org")) assertNull(address, linkAddress(address))
    }
}
