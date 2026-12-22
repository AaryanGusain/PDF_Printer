package com.widgetpreneur.pdfprinter

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.revenuecat.purchases.EntitlementInfo
import com.revenuecat.purchases.OwnershipType
import com.revenuecat.purchases.PeriodType
import com.revenuecat.purchases.Store
import com.revenuecat.purchases.VerificationResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

@RunWith(AndroidJUnit4::class)
class SubscriptionAccessTest {
    private val now = 1_800_000_000_000L
    private val expiry = now + 60_000L

    @Test fun verifiedWeeklyTrialAndCanceledAnnualKeepAccessUntilExpiry() {
        assertEquals(expiry, verifiedPremiumExpiry(entitlement(plan = "weekly", period = PeriodType.TRIAL), now))
        assertEquals(expiry, verifiedPremiumExpiry(entitlement(plan = "yearly", renews = false), now))
        assertNull(verifiedPremiumExpiry(entitlement(plan = "yearly", renews = false), expiry))
    }

    @Test fun missingExpiredUnverifiedAndMismappedEntitlementsKeepAccessLocked() {
        assertNull(verifiedPremiumExpiry(null, now))
        assertNull(verifiedPremiumExpiry(entitlement(active = false), now))
        assertNull(verifiedPremiumExpiry(entitlement(verification = VerificationResult.FAILED), now))
        assertNull(verifiedPremiumExpiry(entitlement(plan = "monthly"), now))
        assertNull(verifiedPremiumExpiry(entitlement(product = "other_product"), now))
        assertNull(verifiedPremiumExpiry(entitlement(store = Store.APP_STORE), now))
    }

    private fun entitlement(
        plan: String = "weekly", product: String = "pdf_printer_premium", active: Boolean = true,
        renews: Boolean = true, period: PeriodType = PeriodType.NORMAL, store: Store = Store.PLAY_STORE,
        verification: VerificationResult = VerificationResult.VERIFIED,
    ) = EntitlementInfo(
        identifier = "premium",
        isActive = active,
        willRenew = renews,
        periodType = period,
        latestPurchaseDate = Date(now),
        originalPurchaseDate = Date(now),
        expirationDate = Date(expiry),
        store = store,
        productIdentifier = product,
        productPlanIdentifier = plan,
        isSandbox = true,
        unsubscribeDetectedAt = if (renews) null else Date(now),
        billingIssueDetectedAt = null,
        ownershipType = OwnershipType.PURCHASED,
        jsonObject = JSONObject(),
        verification = verification,
    )
}
