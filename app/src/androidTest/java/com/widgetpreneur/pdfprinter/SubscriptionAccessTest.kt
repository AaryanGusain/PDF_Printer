package com.widgetpreneur.pdfprinter

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.revenuecat.purchases.CacheFetchPolicy
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.EntitlementInfo
import com.revenuecat.purchases.EntitlementInfos
import com.revenuecat.purchases.OwnershipType
import com.revenuecat.purchases.PeriodType
import com.revenuecat.purchases.PurchasesError
import com.revenuecat.purchases.PurchasesErrorCode
import com.revenuecat.purchases.PurchasesException
import com.revenuecat.purchases.Store
import com.revenuecat.purchases.VerificationResult
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    // What RevenueCat says is what counts, also when its answer comes from the copy on the phone

    @Test fun aRenewalWithoutAConnectionKeepsTheToolsOpen() {
        val renewal = System.currentTimeMillis() + 400
        val phone = Phone(answer(expires = renewal))
        onMain { phone.access.refresh() }
        assertTrue(phone.access.entitled)
        phone.online = false
        Thread.sleep(900)
        assertTrue("The date has passed, RevenueCat still counts it as active", onMain { phone.access.entitled })
        onMain { phone.access.refresh(CacheFetchPolicy.FETCH_CURRENT) }
        assertTrue("Coming back to the app offline", onMain { phone.access.entitled })
        val restarted = Phone(phone.cached, online = false)
        onMain { restarted.access.refresh() }
        assertTrue("Starting the app offline", onMain { restarted.access.entitled })
        assertFalse(onMain { restarted.access.checking })
    }

    @Test fun theToolsCloseAsSoonAsRevenueCatSaysSo() {
        val phone = Phone(answer(expires = System.currentTimeMillis() - 1_000))
        onMain { phone.access.refresh() }
        assertTrue(phone.access.entitled)
        phone.online = false
        phone.cached = answer(expires = System.currentTimeMillis() - 1_000, active = false)
        onMain { phone.access.refresh(CacheFetchPolicy.FETCH_CURRENT) }
        assertFalse("Its tolerance for being offline has run out", onMain { phone.access.entitled })
        phone.online = true
        phone.cached = answer(expires = System.currentTimeMillis() + 60_000)
        onMain { phone.access.refresh(CacheFetchPolicy.FETCH_CURRENT) }
        assertTrue("Renewed", onMain { phone.access.entitled })
        phone.cached = answer(expires = System.currentTimeMillis() + 60_000, active = false)
        onMain { phone.access.refresh(CacheFetchPolicy.FETCH_CURRENT) }
        assertFalse("Refunded before the end", onMain { phone.access.entitled })
    }

    @Test fun nothingButTheVerifiedPlayStorePlanOpensTheTools() {
        for (wrong in listOf(entitlement(verification = VerificationResult.FAILED), entitlement(product = "other_product"),
            entitlement(plan = "monthly"), entitlement(store = Store.APP_STORE), entitlement(active = false), null)) {
            val phone = Phone(answer(wrong))
            onMain { phone.access.refresh() }
            assertFalse(wrong.toString(), onMain { phone.access.entitled })
        }
        assertFalse("No answer at all", Phone(null, online = false).let { phone -> onMain { phone.access.refresh() }; onMain { phone.access.entitled } })
    }

    /** RevenueCat on a phone that can lose its connection. */
    private inner class Phone(var cached: CustomerInfo?, var online: Boolean = true) {
        val access = PremiumAccess(scope, configured = true) { policy ->
            cached?.takeIf { online || policy == CacheFetchPolicy.CACHE_ONLY } ?: throw PurchasesException(PurchasesError(PurchasesErrorCode.NetworkError))
        }
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    @After fun stop() = scope.cancel()

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun answer(expires: Long, active: Boolean = true) = answer(entitlement(active = active, expires = expires))
    private fun answer(premium: EntitlementInfo?) = CustomerInfo(
        EntitlementInfos(if (premium == null) emptyMap() else mapOf("premium" to premium)), emptyMap(), emptyMap(), Date(), 3, Date(now),
        "test", null, null, JSONObject("""{"subscriber":{"subscriptions":{},"non_subscriptions":{}}}"""))

    private fun entitlement(
        plan: String = "weekly", product: String = "pdf_printer_premium", active: Boolean = true,
        renews: Boolean = true, period: PeriodType = PeriodType.NORMAL, store: Store = Store.PLAY_STORE,
        verification: VerificationResult = VerificationResult.VERIFIED, expires: Long = expiry,
    ) = EntitlementInfo(
        identifier = "premium",
        isActive = active,
        willRenew = renews,
        periodType = period,
        latestPurchaseDate = Date(now),
        originalPurchaseDate = Date(now),
        expirationDate = Date(expires),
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
