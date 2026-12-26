package com.widgetpreneur.pdfprinter

import com.revenuecat.purchases.PurchasesErrorCode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words after a purchase that did not work. */
class PurchaseProblemTest {
    @Test fun nobodyIsToldToTryAgainWhenThePlanDoesNotExist() {
        for (code in listOf(PurchasesErrorCode.ProductNotAvailableForPurchaseError, PurchasesErrorCode.ConfigurationError)) {
            assertFalse("$code: ${purchaseProblem(code)}", "ry again." in purchaseProblem(code))
            assertTrue("$code: ${purchaseProblem(code)}", "Nothing was charged" in purchaseProblem(code))
            assertFalse("$code: ${pricesProblem(code)}", "ry again." in pricesProblem(code))
        }
    }

    @Test fun aMissingConnectionIsNamed() {
        val network = PurchasesErrorCode.NetworkError
        assertTrue(purchaseProblem(network), "internet connection" in purchaseProblem(network))
        assertTrue(pricesProblem(network), "internet connection" in pricesProblem(network))
        assertNotEquals(purchaseProblem(network), purchaseProblem(PurchasesErrorCode.ProductNotAvailableForPurchaseError))
    }

    @Test fun aPassingFaultOfTheStoreCanBeTriedAgain() = assertTrue("Try again" in purchaseProblem(PurchasesErrorCode.StoreProblemError))
}
