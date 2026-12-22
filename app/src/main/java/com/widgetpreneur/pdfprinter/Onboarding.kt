package com.widgetpreneur.pdfprinter

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal val EntryBackground = Color(0xFF080E26)
internal val EntrySurface = Color(0xFF151F42)
internal val EntryAccent = Color(0xFF4264F5)
internal val EntryText = Color(0xFFF8F9FF)
internal val EntrySecondary = Color(0xFFBFCBEC)
private val EntryTop = Color(0xFF171D47)
private val PdfTop = Color(0xFF4A1223)
private val PdfBackground = Color(0xFF200C16)
private val PdfAccent = Color(0xFFC32B3F)
private val PdfHighlight = Color(0xFFFFA5AD)
private val PdfSecondary = Color(0xFFF4CBD0)
private val EntryArtworkBorder = Color(0xFF354786)
private val PdfArtworkBorder = Color(0xFF9A394B)
private val DemoReady = Color(0xFF83F0CA)

internal fun Modifier.entryBackground(top: Color = EntryTop, base: Color = EntryBackground) =
    background(Brush.verticalGradient(listOf(top, base, base)))

private enum class IntroStep { WELCOME, PDF, PRINT, SCAN, PRINTER_DEMO }

@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    var current by rememberSaveable { mutableStateOf(IntroStep.WELCOME) }
    var lastShown by rememberSaveable { mutableStateOf<IntroStep?>(null) }
    LaunchedEffect(current) {
        if (current != lastShown) {
            Analytics.event("onboarding_step_viewed", mapOf("step" to current.name.lowercase(), "step_number" to current.ordinal + 1))
            lastShown = current
        }
    }
    fun finish(reason: String) {
        Analytics.event("onboarding_completed", mapOf("exit" to reason))
        onFinish()
    }
    val back: () -> Unit = { Analytics.tap(current.name.lowercase(), "back"); current = IntroStep.entries[(current.ordinal - 1).coerceAtLeast(0)] }
    BackHandler(current != IntroStep.WELCOME, onBack = back)
    val pdf = current == IntroStep.PDF
    val top by animateColorAsState(if (pdf) PdfTop else EntryTop, label = "Onboarding top color")
    val base by animateColorAsState(if (pdf) PdfBackground else EntryBackground, label = "Onboarding background")
    val accent by animateColorAsState(if (pdf) PdfAccent else EntryAccent, label = "Onboarding accent")

    Box(Modifier.fillMaxSize().entryBackground(top, base).safeDrawingPadding(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 580.dp).fillMaxSize().padding(horizontal = 22.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 57.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(accent, RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Print, null, Modifier.size(20.dp), tint = EntryText)
                }
                Text("PDF PRINTER", Modifier.padding(start = 10.dp).weight(1f),
                    color = EntryText, style = MaterialTheme.typography.titleSmall, letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.ExtraBold)
                if (current != IntroStep.WELCOME) IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = EntryText)
                }
            }
            AnimatedContent(targetState = current, modifier = Modifier.weight(1f), transitionSpec = {
                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { direction * it / 9 })
                    .togetherWith(fadeOut(tween(130)) + slideOutHorizontally(tween(180)) { -direction * it / 12 })
            }, label = "Onboarding step") { step ->
                when (step) {
                    IntroStep.WELCOME -> IntroBenefitPage(step, "ALL YOUR\nDOCUMENT TOOLS", R.drawable.entry_welcome,
                        "Create documents and PDFs, edit and sign, scan paper, and print from your phone.")
                    IntroStep.PDF -> IntroBenefitPage(step, "CREATE & EDIT\nPDFs", R.drawable.entry_pdf_tools) {
                        PdfCapability(Icons.Rounded.AddCircleOutline, "Create PDFs",
                            "Start from text, photos, Word, Excel, or PowerPoint.")
                        PdfCapability(Icons.Rounded.EditNote, "Edit & sign",
                            "Add text, fill forms, and place signatures.")
                        PdfCapability(Icons.Rounded.LibraryAdd, "Organize pages",
                            "Merge, extract, reorder, or remove PDF pages.")
                        PdfCapability(Icons.Rounded.IosShare, "Convert PDFs",
                            "Export to Word, Excel, PowerPoint, or images.")
                    }
                    IntroStep.PRINT -> IntroBenefitPage(step, "PRINT FROM\nYOUR PHONE", R.drawable.entry_print,
                        "Print documents, photos, and scans on compatible printers through Android.")
                    IntroStep.SCAN -> IntroBenefitPage(step, "SCAN. SIGN.\nSEND.", R.drawable.entry_pdf,
                        "Turn paper into PDFs, sign forms on screen, and share the finished file.")
                    IntroStep.PRINTER_DEMO -> PrinterDemo { if (current == IntroStep.PRINTER_DEMO) finish("demo_finished") }
                }
            }
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (current == IntroStep.PRINTER_DEMO) {
                    TextButton(onClick = { Analytics.tap("printer_demo", "skip"); finish("skip") }) { Text("Skip to plans", color = EntrySecondary) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IntroStep.entries.forEach { step ->
                            val selected = current == step
                            val color = if (pdf) {
                                if (selected) PdfHighlight else Color(0xFF703446)
                            } else {
                                if (selected) Color(0xFF99ADFF) else Color(0xFF344575)
                            }
                            Box(Modifier.size(if (selected) 24.dp else 7.dp, 7.dp).background(color, CircleShape))
                        }
                    }
                    EntryButton("CONTINUE", icon = Icons.AutoMirrored.Rounded.ArrowForward, color = accent) {
                        Analytics.tap(current.name.lowercase(), "continue")
                        IntroStep.entries.getOrNull(current.ordinal + 1)?.let { current = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun IntroBenefitPage(
    step: IntroStep, headline: String, @DrawableRes artwork: Int, description: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val pdf = step == IntroStep.PDF
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val artworkFraction = when (step) {
            IntroStep.PDF -> .36f
            IntroStep.WELCOME -> .54f
            else -> .60f
        }
        val artHeight = (maxHeight * artworkFraction).coerceIn(150.dp, 450.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 7.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            EntryArtwork(artwork, Modifier.fillMaxWidth().height(artHeight), animate = true,
                border = if (pdf) PdfArtworkBorder else EntryArtworkBorder)
            Column(verticalArrangement = Arrangement.spacedBy(if (pdf) 12.dp else 8.dp)) {
                EntryHeadline(headline, detail = "Step ${step.ordinal + 1} of ${IntroStep.entries.size}")
                if (description != null) {
                    Text(description, color = EntrySecondary, style = MaterialTheme.typography.bodyLarge)
                }
                content()
            }
        }
    }
}

@Composable
private fun PdfCapability(icon: ImageVector, title: String, description: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(37.dp).background(Color(0xFF512031), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint = PdfHighlight)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = EntryText, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            Text(description, color = PdfSecondary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PrinterDemo(onFinish: () -> Unit) {
    val finish by rememberUpdatedState(onFinish)
    val accessibility = LocalAccessibilityManager.current
    var found by rememberSaveable { mutableStateOf(false) }
    val progress = remember { Animatable(if (found) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!found) {
            if (ValueAnimator.areAnimatorsEnabled()) {
                progress.animateTo(1f, tween(durationMillis = 2300, easing = FastOutSlowInEasing))
            } else progress.snapTo(1f)
            found = true
        }
        delay(accessibility?.calculateRecommendedTimeoutMillis(1800L, containsText = true, containsIcons = true) ?: 1800L)
        finish()
    }
    val tint by animateColorAsState(if (found) DemoReady else Color(0xFFACBEFF), label = "Printer status color")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(21.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 205.dp).aspectRatio(1.52f)
            .clip(RoundedCornerShape(24.dp)).background(Brush.radialGradient(listOf(Color(0xFF22387B), EntrySurface))),
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension * .38f
                for (ring in 1..3) {
                    drawCircle(tint.copy(alpha = .25f - ring * .042f), radius * ring / 3f, style = Stroke(1.2.dp.toPx()))
                }
                if (!found) {
                    val wave = (.13f + .90f * progress.value) * radius
                    drawCircle(tint.copy(alpha = .37f), wave, style = Stroke(2.dp.toPx()))
                    val marker = Offset(center.x + radius * .73f, center.y - radius * .68f)
                    drawCircle(tint.copy(alpha = .64f), 4.dp.toPx(), marker)
                }
            }
            Box(Modifier.size(80.dp).background(EntrySurface, RoundedCornerShape(24.dp))
                .border(1.dp, tint.copy(alpha = .6f), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                Icon(if (found) Icons.Rounded.Check else Icons.Rounded.Print, null, Modifier.size(42.dp), tint = tint)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
        }) {
            Text("PRINTER SETUP DEMO", color = tint, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.8.sp,
                style = MaterialTheme.typography.labelLarge)
            EntryHeadline(if (found) "PRINTER\nFOUND" else "SEARCHING\nFOR PRINTER")
            Text(if (found) "Sample printer found. You’ll choose your real printer in Android."
                else "This demo shows how printer setup works. Your printer is selected in Android.",
                color = EntrySecondary, style = MaterialTheme.typography.bodyLarge)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (found) Icons.Rounded.Check else Icons.Rounded.Wifi, null, Modifier.size(19.dp), tint = tint)
                Text(if (found) "Demo complete" else "Demo progress", Modifier.weight(1f).padding(start = 8.dp),
                    color = EntryText, style = MaterialTheme.typography.labelLarge)
                Text("${(progress.value * 100).roundToInt()}%", Modifier.clearAndSetSemantics {},
                    color = tint, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            LinearProgressIndicator(progress = { progress.value }, modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = tint, trackColor = Color(0xFF293B76), gapSize = 0.dp)
        }
    }
}

@Composable
internal fun EntryHeadline(text: String, detail: String? = null, compact: Boolean = false) {
    Text(text, Modifier.semantics {
        heading()
        if (detail != null) stateDescription = detail
    }, color = EntryText, fontWeight = FontWeight.Black, fontSize = if (compact) 33.sp else 42.sp,
        lineHeight = if (compact) 35.sp else 43.sp, letterSpacing = (-.8).sp)
}

@Composable
internal fun EntryArtwork(@DrawableRes artwork: Int, modifier: Modifier, animate: Boolean = false,
                          border: Color = EntryArtworkBorder) {
    val scale = remember { Animatable(if (animate && ValueAnimator.areAnimatorsEnabled()) 1.065f else 1f) }
    LaunchedEffect(artwork) {
        if (scale.value != 1f) scale.animateTo(1f, tween(720, easing = FastOutSlowInEasing))
    }
    val shape = RoundedCornerShape(24.dp)
    Box(modifier.clip(shape).background(EntrySurface).border(1.dp, border, shape)) {
        Image(painterResource(artwork), null, Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }, contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun EntryButton(text: String, enabled: Boolean = true, icon: ImageVector? = null,
                         color: Color = EntryAccent, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 61.dp),
        shape = RoundedCornerShape(19.dp), colors = ButtonDefaults.buttonColors(
            containerColor = color, contentColor = Color.White,
            disabledContainerColor = Color(0xFF273659), disabledContentColor = Color(0xFFA5B3D5),
        )) {
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold, letterSpacing = .65.sp)
        if (icon != null) {
            Spacer(Modifier.width(9.dp))
            Icon(icon, null, Modifier.size(20.dp))
        }
    }
}
