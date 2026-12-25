package com.widgetpreneur.pdfprinter

import com.revenuecat.purchases.PurchasesErrorCode

/** What to tell someone whose purchase or restore did not work. "Try again" only where that can help. */
internal fun purchaseProblem(code: PurchasesErrorCode): String = when (code) {
    PurchasesErrorCode.PaymentPendingError -> "Google Play is waiting for payment. Access will become available after payment is confirmed."
    PurchasesErrorCode.ProductAlreadyPurchasedError -> "This Google Play account already has a purchase. Select Restore purchases to recover access."
    PurchasesErrorCode.ProductNotAvailableForPurchaseError, PurchasesErrorCode.ConfigurationError ->
        "Google Play doesn’t offer this plan to this account at the moment. Nothing was charged. Trying again won’t change that. Please write to Support."
    PurchasesErrorCode.PurchaseNotAllowedError, PurchasesErrorCode.InsufficientPermissionsError ->
        "Google Play doesn’t allow purchases on this phone or with this account. Nothing was charged."
    PurchasesErrorCode.NetworkError ->
        "Couldn’t reach Google Play. Check your internet connection and try again."
    else -> "Couldn’t complete this request with Google Play. Try again."
}

/** Why there are no prices to show. */
internal fun pricesProblem(code: PurchasesErrorCode): String = when (code) {
    PurchasesErrorCode.NetworkError -> "Couldn’t load prices from Google Play. Check your internet connection and try again."
    PurchasesErrorCode.ProductNotAvailableForPurchaseError, PurchasesErrorCode.ConfigurationError -> "Google Play doesn’t offer these plans to this account at the moment."
    else -> "Couldn’t load prices from Google Play. Try again."
}
