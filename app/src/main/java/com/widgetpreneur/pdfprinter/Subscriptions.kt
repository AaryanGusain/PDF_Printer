package com.widgetpreneur.pdfprinter

import android.app.Activity
import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.revenuecat.purchases.CacheFetchPolicy
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.EntitlementInfo
import com.revenuecat.purchases.EntitlementVerificationMode
import com.revenuecat.purchases.Package
import com.revenuecat.purchases.PurchaseParams
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesErrorCode
import com.revenuecat.purchases.PurchasesException
import com.revenuecat.purchases.PurchasesTransactionException
import com.revenuecat.purchases.Store
import com.revenuecat.purchases.awaitCustomerInfo
import com.revenuecat.purchases.awaitOfferings
import com.revenuecat.purchases.awaitPurchase
import com.revenuecat.purchases.awaitRestore
import com.revenuecat.purchases.models.SubscriptionOption
import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PREMIUM_ENTITLEMENT = "premium"
private const val PREMIUM_OFFERING = "default"
private const val PREMIUM_PRODUCT = "pdf_printer_premium"
private const val WEEKLY_TRIAL = "weekly:three-day-trial"

internal enum class BillingPeriod(val id: String, val title: String, val unit: String) {
    WEEKLY("weekly", "Weekly", "week"),
    YEARLY("yearly", "Yearly", "year"),
}

internal data class SubscriptionPlan(val option: SubscriptionOption, val price: String, val hasTrial: Boolean)

internal class Subscriptions(application: Application, private val scope: CoroutineScope) {
    private val sdk = BuildConfig.REVENUECAT_ANDROID_KEY.takeIf(String::isNotBlank)?.let { key ->
        if (Purchases.isConfigured) Purchases.sharedInstance
        else Purchases.configure(PurchasesConfiguration.Builder(application, key)
            .entitlementVerificationMode(EntitlementVerificationMode.INFORMATIONAL).build())
    }
    val configured get() = sdk != null
    private val access = PremiumAccess(scope, configured) { policy -> checkNotNull(sdk).awaitCustomerInfo(policy) }
    val checkingAccess get() = access.checking
    val entitled get() = access.entitled
    var plans by mutableStateOf<Map<BillingPeriod, SubscriptionPlan>>(emptyMap())
        private set
    var loadingPlans by mutableStateOf(false)
        private set
    var planError by mutableStateOf<String?>(null)
        private set
    var action by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    init {
        sdk?.updatedCustomerInfoListener = UpdatedCustomerInfoListener { info ->
            scope.launch { access.update(info) }
        }
    }

    fun refreshAccess() {
        if (sdk != null && action == null) access.refresh()
    }

    fun loadPlans() {
        val purchases = sdk ?: return
        if (loadingPlans || action != null) return
        loadingPlans = true
        planError = null
        scope.launch {
            try {
                val offering = purchases.awaitOfferings().getOffering(PREMIUM_OFFERING)
                plans = buildMap {
                    subscriptionPlan(offering?.weekly, BillingPeriod.WEEKLY)?.let { put(BillingPeriod.WEEKLY, it) }
                    subscriptionPlan(offering?.annual, BillingPeriod.YEARLY)?.let { put(BillingPeriod.YEARLY, it) }
                }
                if (plans.isEmpty()) planError = "Subscription plans are currently unavailable from Google Play."
            } catch (_: PurchasesException) {
                plans = emptyMap()
                planError = "Couldn’t load prices from Google Play. Try again."
            } finally {
                loadingPlans = false
            }
        }
    }

    fun purchase(activity: Activity, period: BillingPeriod) {
        val purchases = sdk ?: return
        val plan = plans[period] ?: return
        runAction("Opening Google Play…") {
            val purchase = purchases.awaitPurchase(PurchaseParams.Builder(activity, plan.option).build())
            access.update(purchase.customerInfo)
            if (!entitled) message = "Google Play is still verifying this purchase. Try Restore purchases in a moment."
        }
    }

    fun restore() {
        val purchases = sdk ?: return
        runAction("Restoring purchases…") {
            access.update(purchases.awaitRestore())
            message = if (entitled) "Subscription restored."
                else "No active subscription was found for this Google Play account."
        }
    }

    fun dismissMessage() { message = null }

    fun close() {
        sdk?.removeUpdatedCustomerInfoListener()
    }

    private fun runAction(label: String, work: suspend () -> Unit) {
        if (action != null) return
        action = label
        message = null
        access.stopRefresh()
        scope.launch {
            try {
                work()
            } catch (failure: PurchasesException) {
                message = when {
                    failure is PurchasesTransactionException && failure.userCancelled -> null
                    failure.error.code == PurchasesErrorCode.PaymentPendingError ->
                        "Google Play is waiting for payment. Access will become available after payment is confirmed."
                    failure.error.code == PurchasesErrorCode.ProductAlreadyPurchasedError ->
                        "This Google Play account already has a purchase. Select Restore purchases to recover access."
                    else -> "Couldn’t complete this request with Google Play. Try again."
                }
            } finally {
                action = null
            }
        }
    }
}

/**
 * Whether the paid tools are open. RevenueCat decides that, also without a connection: its copy on the phone stays good for a few
 * days, because a renewal can fall on a day in a plane. This class only asks at the right moments.
 */
internal class PremiumAccess(
    private val scope: CoroutineScope, configured: Boolean, private val ask: suspend (CacheFetchPolicy) -> CustomerInfo,
) {
    var checking by mutableStateOf(configured)
        private set
    var entitled by mutableStateOf(false)
        private set
    private var lastCustomerInfo = Long.MIN_VALUE
    private var refreshJob: Job? = null
    private var nextCheck: Job? = null

    fun refresh(policy: CacheFetchPolicy = CacheFetchPolicy.NOT_STALE_CACHED_OR_CURRENT) {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            try {
                if (checking) updateFromPhone()
                update(ask(policy))
            } catch (_: PurchasesException) {
                updateFromPhone()
            } finally {
                checking = false
            }
        }
    }

    private suspend fun updateFromPhone() {
        try {
            update(ask(CacheFetchPolicy.CACHE_ONLY))
        } catch (_: PurchasesException) {
            // A fresh install has no copy to restore access from.
        }
    }

    fun stopRefresh() { refreshJob?.cancel() }

    fun update(info: CustomerInfo) {
        if (info.requestDate.time < lastCustomerInfo) return
        lastCustomerInfo = info.requestDate.time
        val before = entitled
        val premium = info.entitlements.active[PREMIUM_ENTITLEMENT]
        entitled = unlocksPremium(premium)
        nextCheck?.cancel()
        if (!entitled && !before) return
        // The next news is due at the renewal. Around that date it can take a while: the phone may be offline, or the store late.
        val now = System.currentTimeMillis()
        val renewal = verifiedPremiumExpiry(premium, now)
        nextCheck = scope.launch {
            delay(if (renewal != null) renewal - now else RECHECK_MILLIS)
            refreshJob?.join()
            refresh(CacheFetchPolicy.FETCH_CURRENT)
        }
    }

    private companion object { const val RECHECK_MILLIS = 5 * 60_000L }
}

internal fun unlocksPremium(entitlement: EntitlementInfo?): Boolean =
    entitlement != null && entitlement.isActive && entitlement.verification.isVerified && entitlement.store == Store.PLAY_STORE
        && entitlement.productIdentifier == PREMIUM_PRODUCT
        && entitlement.productPlanIdentifier in setOf(BillingPeriod.WEEKLY.id, BillingPeriod.YEARLY.id)

/** The date of the next renewal or the end, while it is still ahead. */
internal fun verifiedPremiumExpiry(entitlement: EntitlementInfo?, now: Long): Long? =
    entitlement?.takeIf(::unlocksPremium)?.expirationDate?.time?.takeIf { it > now }

private fun subscriptionPlan(packageInfo: Package?, period: BillingPeriod): SubscriptionPlan? {
    val product = packageInfo?.product ?: return null
    if (product.id != "$PREMIUM_PRODUCT:${period.id}") return null
    val options = product.subscriptionOptions ?: return null
    val base = options.firstOrNull { it.isBasePlan && it.id == period.id } ?: return null
    val pricing = base.fullPricePhase ?: return null
    val trial = options.firstOrNull {
        period == BillingPeriod.WEEKLY && it.id == WEEKLY_TRIAL && it.freePhase?.billingPeriod?.iso8601 == "P3D"
            && it.fullPricePhase?.price == pricing.price
    }
    return SubscriptionPlan(trial ?: base, pricing.price.formatted, trial != null)
}

internal val googlePlaySubscriptionPage: Uri = Uri.parse("https://play.google.com/store/account/subscriptions")
    .buildUpon().appendQueryParameter("sku", PREMIUM_PRODUCT)
    .appendQueryParameter("package", BuildConfig.APPLICATION_ID).build()
