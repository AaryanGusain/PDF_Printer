package com.widgetpreneur.pdfprinter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Height is what is missing in this window, for example on a phone held sideways. */
@Composable
internal fun lowWindow(): Boolean = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.run { height.toDp() < 480.dp && width.toDp() >= 560.dp } }

/**
 * A page that is being worked on, between the tools above and below it. In a low window, such as on a phone held
 * sideways, the tools would leave no room for the page, so they move beside it if the window is wide enough for both.
 */
@Composable
internal fun PageWorkspace(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    above: @Composable ColumnScope.() -> Unit = {},
    page: @Composable (Modifier) -> Unit,
    below: @Composable ColumnScope.() -> Unit,
) = BoxWithConstraints(modifier.fillMaxSize()) {
    if (maxHeight < 480.dp && maxWidth >= 560.dp) {
        val toolWidth = (maxWidth / 2).coerceAtMost(380.dp)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            page(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.width(toolWidth).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing)) {
                above()
                below()
            }
        }
    } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(spacing)) {
        above()
        page(Modifier.weight(1f).fillMaxWidth())
        below()
    }
}
