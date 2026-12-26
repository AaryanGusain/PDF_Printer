package com.widgetpreneur.pdfprinter

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

private val Royal = Color(0xFF463AD9)
private val Ink = Color(0xFF201A43)
private val Mint = Color(0xFFC4F1E0)

enum class ActionTone(
    internal val light: ActionColors,
    internal val dark: ActionColors,
) {
    INDIGO(ActionColors(0xFFE4EAFF, 0xFF2745B9), ActionColors(0xFF28345E, 0xFFBFCCFF)),
    VIOLET(ActionColors(0xFFEDE4FF, 0xFF6136A2), ActionColors(0xFF3A285B, 0xFFDEC8FF)),
    MINT(ActionColors(0xFFDAF4E9, 0xFF08624F), ActionColors(0xFF183E35, 0xFFA4EBD3)),
    APRICOT(ActionColors(0xFFFFE9D8, 0xFF943B18), ActionColors(0xFF4A3025, 0xFFFFC7A7)),
    PDF_RED(ActionColors(0xFFFFE8E5, 0xFFAB302C), ActionColors(0xFF512C2A, 0xFFFFB5AF)),
    ROSE(ActionColors(0xFFFCE4EE, 0xFF9B2852), ActionColors(0xFF50283F, 0xFFFFB7D6)),
    AQUA(ActionColors(0xFFDCF2F7, 0xFF095E70), ActionColors(0xFF183C47, 0xFFA7E8F2));

    @Composable
    internal fun colors(): ActionColors = if (isSystemInDarkTheme()) dark else light
}

internal class ActionColors(container: Long, ink: Long) {
    val container = Color(container)
    val ink = Color(ink)
}

@Composable
fun PrinterTheme(content: @Composable () -> Unit) {
    val color = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Color(0xFFC7C0FF), onPrimary = Color(0xFF2C2081),
        primaryContainer = Color(0xFF362B76), onPrimaryContainer = Color(0xFFE5DFFF),
        background = Color(0xFF171624), onBackground = Color(0xFFF3EEFF),
        surface = Color(0xFF211F32), onSurface = Color(0xFFF3EEFF),
        surfaceVariant = Color(0xFF342F48), onSurfaceVariant = Color(0xFFCEC8E0),
        outline = Color(0xFF948BAA), outlineVariant = Color(0xFF403A54)
    ) else lightColorScheme(
        primary = Royal, onPrimary = Color.White,
        primaryContainer = Color(0xFFE9E4FF), onPrimaryContainer = Color(0xFF362694),
        background = Color(0xFFF7F6FC), onBackground = Ink,
        surface = Color.White, onSurface = Ink,
        surfaceVariant = Color(0xFFF0EDF8), onSurfaceVariant = Color(0xFF544D69),
        outline = Color(0xFF80768F), outlineVariant = Color(0xFFE4DFEF)
    )
    MaterialTheme(colorScheme = color) {
        CompositionLocalProvider(LocalContentColor provides color.onBackground, content = content)
    }
}

@Composable
fun PrimaryAction(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
                  enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 53.dp),
        shape = RoundedCornerShape(15.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(21.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(label, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun IconBox(icon: ImageVector, size: Dp = 44.dp, tone: ActionTone? = null) {
    val colors = tone?.colors()
    val palette = MaterialTheme.colorScheme
    Box(Modifier.size(size).background(colors?.container ?: palette.primaryContainer, RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * .53f), tint = colors?.ink ?: palette.onPrimaryContainer)
    }
}

@Composable
fun ActionRow(title: String, summary: String, icon: ImageVector, modifier: Modifier = Modifier,
              tone: ActionTone? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 68.dp)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        IconBox(icon, tone = tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(21.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun StudioArtwork(@DrawableRes artwork: Int, modifier: Modifier = Modifier) {
    Image(painterResource(artwork), null, modifier, alignment = Alignment.CenterEnd,
        contentScale = ContentScale.Crop)
}

@Composable
fun PrinterArtwork(sample: Boolean, height: Dp = 220.dp) {
    val animated = remember { ValueAnimator.areAnimatorsEnabled() }
    val slide = remember { Animatable(if (animated) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (animated) slide.animateTo(1f, spring(dampingRatio = .67f, stiffness = Spring.StiffnessLow))
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(25.dp)).background(Color(0xFF0B102E)),
        contentAlignment = Alignment.Center
    ) {
        StudioArtwork(R.drawable.product_print_studio, Modifier.fillMaxSize())
        val unit = minOf(maxWidth.value / 330f, maxHeight.value / 215f)
        Box(Modifier.offset(x = (-91).dp * unit, y = (28 - 28 * slide.value).dp * unit).size(58.dp * unit)
            .graphicsLayer { alpha = slide.value.coerceIn(0f, 1f) }
            .background(Mint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (sample) Icons.Rounded.Check else Icons.Rounded.Wifi, null, Modifier.size(28.dp * unit), tint = Ink)
        }
    }
}

/**
 * A dialog that stays above the keyboard and scrolls when there is less room than it needs, for example with large text.
 * Typed or drawn work is only given up with Cancel, so a touch beside such a dialog must not close it. A long list scrolls by itself.
 */
@Composable
internal fun AppDialog(
    title: String, onDismiss: () -> Unit, confirmButton: @Composable () -> Unit, dismissButton: (@Composable () -> Unit)? = null,
    closeOutside: Boolean = true, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(onDismiss, confirmButton, Modifier.imePadding(), dismissButton, title = { Text(title) }, text = {
        Column(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier, Arrangement.spacedBy(8.dp), content = content)
    }, properties = DialogProperties(dismissOnClickOutside = closeOutside, decorFitsSystemWindows = false))
}

/** One of a few choices. The tick shows the chosen one also to people who can’t tell the colors apart. */
@Composable
internal fun ChoiceChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit) = FilterChip(selected, onClick, label,
    leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null)

/**
 * One tap counts on one page only. After [page] changes, touches are ignored for as long as a double tap takes, because the second
 * tap of an impatient finger was meant for the button that has just gone.
 */
@Composable
internal fun Modifier.oneTapPerPage(page: Any): Modifier {
    val wait = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var settled by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(page) {
        val shown = withFrameMillis { it }
        while (withFrameMillis { it } - shown < wait) Unit
        settled = page
    }
    return pointerInput(page) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (settled != page) event.changes.forEach { it.consume() }
            }
        }
    }
}

/** Something that this PDF does not allow. It stays where people look for it, and a tap says why it can’t be used. */
internal fun Modifier.refused(refused: Boolean): Modifier =
    if (refused) alpha(.45f).semantics { stateDescription = "Not allowed by this PDF" } else this
