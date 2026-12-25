package com.widgetpreneur.pdfprinter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrintCheckTest {
    @Test fun onScreenAJobIsFollowedUntilItEnds() {
        assertEquals(1_500L, nextPrintCheck(active = true, failedIsListed = false, away = null))
        assertEquals("Android can restart a failed one", 5_000L, nextPrintCheck(active = false, failedIsListed = true, away = null))
        assertNull(nextPrintCheck(active = false, failedIsListed = false, away = null))
    }

    @Test fun aPrinterThatIsOffDoesNotKeepTheAppBusyInTheBackground() {
        assertEquals("Most jobs end soon", 5_000L, nextPrintCheck(active = true, failedIsListed = false, away = 60_000L))
        assertNull(nextPrintCheck(active = true, failedIsListed = false, away = 120_000L))
        assertNull(nextPrintCheck(active = false, failedIsListed = true, away = 0L))
    }
}
