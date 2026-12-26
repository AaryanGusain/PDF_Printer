package com.widgetpreneur.pdfprinter

import android.net.nsd.NsdManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class OfferPrice(val price: String, val hasTrial: Boolean)
private val TrialTint = Color(0xFF98F3D5)
private val ExamplePrices = mapOf(
    BillingPeriod.WEEKLY to OfferPrice("$6.99", hasTrial = true),
    BillingPeriod.YEARLY to OfferPrice("$49.99", hasTrial = false),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OfferScreen(model: WorkspaceModel, buy: (BillingPeriod) -> Unit, manage: () -> Unit,
                         printSettings: () -> Unit) {
    var reviewDialog by remember { mutableStateOf(false) }
    if (reviewDialog) ReviewerAccessDialog(model) { reviewDialog = false }
    var checkingPrinter by rememberSaveable { mutableStateOf(false) }
    if (checkingPrinter) PrinterCheckDialog(printSettings) { checkingPrinter = false }
    val subscriptions = model.subscriptions
    val preview = model.previewBilling
    var trackedView by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!trackedView) { Analytics.event("paywall_viewed"); trackedView = true } }
    var choice by rememberSaveable { mutableStateOf(BillingPeriod.WEEKLY) }
    val prices = if (preview) ExamplePrices else subscriptions.plans.mapValues { (_, plan) ->
        OfferPrice(plan.price, plan.hasTrial)
    }
    val selected = choice.takeIf { it in prices } ?: prices.keys.firstOrNull() ?: choice
    val selectedPrice = prices[selected]
    val purchasing = subscriptions.action != null
    val largeText = LocalDensity.current.fontScale >= 1.35f
    LaunchedEffect(subscriptions) { subscriptions.loadPlans() }

    val buttonLabel = subscriptions.action ?: when {
        selectedPrice?.hasTrial == true -> "START 3-DAY FREE TRIAL"
        selectedPrice == null && subscriptions.loadingPlans -> "CHECKING PRICES…"
        selectedPrice == null -> "PLANS UNAVAILABLE"
        selected == BillingPeriod.YEARLY -> "SUBSCRIBE YEARLY"
        else -> "SUBSCRIBE WEEKLY"
    }

    val uriHandler = LocalUriHandler.current
    val checkout: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            EntryButton(buttonLabel, enabled = !purchasing && !subscriptions.loadingPlans && selectedPrice != null) {
                Analytics.tap("paywall", "subscribe_" + selected.name.lowercase())
                if (preview) model.unlockPreview() else buy(selected)
            }
            val terms = selectedPrice?.let {
                val rate = "${it.price} per ${selected.unit}"
                if (it.hasTrial) "3 days free, then $rate. Auto-renews. Cancel in Google Play."
                else "$rate starting today. Auto-renews. Cancel in Google Play."
            }
            if (terms != null) Text(terms, textAlign = TextAlign.Center, color = EntryText,
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            if (preview) Text("Demo only. No purchase or trial starts.", textAlign = TextAlign.Center,
                color = EntrySecondary, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                OfferLink("Restore purchases", enabled = !purchasing && (preview || subscriptions.configured),
                    onClick = if (preview) model::unlockPreview else subscriptions::restore)
                OfferLink("Open My Files", onClick = model::openSavedFiles)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(top = 10.dp, bottom = 7.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            model.waitingNotice?.let {
                Text(it, Modifier.fillMaxWidth().background(Color(0xFF1E4A45), RoundedCornerShape(14.dp)).padding(12.dp), color = EntryText,
                    style = MaterialTheme.typography.bodyMedium)
            }
            EntryArtwork(R.drawable.entry_trial, Modifier.fillMaxWidth().height(92.dp))
            if (preview) {
                Text("SUBSCRIPTION PREVIEW · EXAMPLE U.S. PRICES", color = Color(0xFFAABEFF),
                    fontWeight = FontWeight.Bold, letterSpacing = .7.sp, style = MaterialTheme.typography.labelSmall)
            }
            // Google’s testers open the tools with a code. Customers have none, so nothing on the page points to it.
            Box(Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { reviewDialog = true }) }) {
                EntryHeadline("PRINT. SCAN.\nGET IT DONE.", compact = true)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PremiumBenefit("Print documents and photos")
                PremiumBenefit("Scan paper and build multipage PDFs")
                PremiumBenefit("Edit, sign, and convert PDFs")
            }

            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BillingPeriod.entries.forEach { period ->
                    OfferPlan(period, prices[period], selected == period, subscriptions.loadingPlans, purchasing) {
                        Analytics.tap("paywall", "select_" + period.name.lowercase())
                        choice = period
                    }
                }
            }

            if (!preview) {
                val error = subscriptions.planError ?: "Google Play billing is unavailable in this build."
                    .takeUnless { subscriptions.configured }
                if (error != null) {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFC5CA))
                }
                Text("A subscription unlocks Premium tools. Saved files remain available.", color = EntrySecondary,
                    style = MaterialTheme.typography.bodySmall)
                if (error != null && subscriptions.configured) OfferLink("Retry prices", onClick = subscriptions::loadPlans)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                OfferLink("Check printer setup", onClick = { checkingPrinter = true })
                if (!preview) OfferLink("Manage subscription", enabled = !purchasing, onClick = manage)
                for ((label, url) in helpLinks) OfferLink(label, onClick = {
                    runCatching { uriHandler.openUri(url) }.onFailure { model.error = "Couldn’t open the browser." }
                })
            }
            if (largeText) checkout()
        }
        if (!largeText) checkout()
    }
}

@Composable
private fun OfferPlan(period: BillingPeriod, price: OfferPrice?, active: Boolean, loading: Boolean,
                      purchasing: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    val featured = active && price != null
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(if (featured) Color(0xFF233368) else EntrySurface)
        .border(if (featured) 1.5.dp else 1.dp, if (featured) Color(0xFF8DA4FF) else Color(0xFF38497C), shape)
        .selectable(active, enabled = !purchasing && price != null, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(period.title, style = MaterialTheme.typography.titleMedium, color = EntryText, fontWeight = FontWeight.ExtraBold)
            if (price?.hasTrial == true) Text("3 DAYS FREE", color = TrialTint, fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.titleMedium, letterSpacing = .5.sp)
            val terms = when {
                price?.hasTrial == true -> "Then ${price.price} per ${period.unit}"
                price != null -> "${price.price} per ${period.unit} starting today"
                loading -> "Checking price…"
                else -> "Price unavailable"
            }
            Text(terms, color = EntrySecondary, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium)
        }
        Icon(if (featured) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            null, tint = if (featured) Color(0xFFB7C8FF) else Color(0xFF8796BD))
    }
}

@Composable
private fun PremiumBenefit(label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Check, null, Modifier.size(19.dp), tint = TrialTint)
        Text(label, color = EntryText, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun OfferLink(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = { Analytics.tap("paywall", text.lowercase().replace(' ', '_')); onClick() }, enabled = enabled, colors = ButtonDefaults.textButtonColors(
        contentColor = EntrySecondary, disabledContentColor = Color(0xFF7B89AF),
    )) { Text(text, textAlign = TextAlign.Center) }
}

/** People ask this before they pay: is there a printer that this phone can reach? */
@Composable
private fun PrinterCheckDialog(printSettings: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val search = remember { DeviceSearch(context.getSystemService(NsdManager::class.java)) }
    var round by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(round) { search.run() }
    val printers = search.devices.filter { it.kind == NetworkDeviceKind.PRINTER }
    val searching = printers.isEmpty() && search.state in listOf(DeviceSearch.State.IDLE, DeviceSearch.State.SEARCHING)
    AppDialog(when {
        printers.isNotEmpty() -> "Printer found"
        searching -> "Looking for printers…"
        else -> "No printer found"
    }, close, { TextButton(onClick = close) { Text("Close") } }, closeOutside = false) {
        Text(when {
            printers.isNotEmpty() -> "On your Wi-Fi. You choose it in Android’s print window when you print."
            searching -> "This takes a few seconds."
            search.state == DeviceSearch.State.IMPOSSIBLE -> "This phone can’t search right now. Android’s printing settings show the printers it knows."
            else -> "Turn your printer on and connect this phone to the same Wi-Fi. Some printers need the app of their maker, which you can add in Android’s printing settings."
        }, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        for (printer in printers) Text(printer.name, fontWeight = FontWeight.Bold)
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (printers.isEmpty()) TextButton(onClick = { round++ }) { Text("Search again") }
        TextButton(onClick = printSettings) { Text("Android printing settings") }
    }
}

internal val helpLinks = listOf(
    "Privacy policy" to "https://getpdfprinter.com/privacy",
    "Support" to "https://getpdfprinter.com/support",
)

@Composable
private fun ReviewerAccessDialog(model: WorkspaceModel, close: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AppDialog("Review access", close, confirmButton = {
        TextButton(enabled = code.isNotBlank() && !checking, onClick = {
            checking = true
            scope.launch {
                error = model.verifyReviewer(code.trim())
                checking = false
                if (error == null) close()
            }
        }) { Text(if (checking) "Checking…" else "Unlock") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } }) {
        OutlinedTextField(value = code, onValueChange = { code = it.take(128); error = null },
            label = { Text("Reviewer code") }, singleLine = true, enabled = !checking,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
            isError = error != null, supportingText = { error?.let { Text(it) } })
    }
}
