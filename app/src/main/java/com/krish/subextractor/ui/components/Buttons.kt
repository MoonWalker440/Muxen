// SPDX-License-Identifier: GPL-2.0-or-later
// Material 3 buttons with an outline that can be seen on a black screen. They take the place of the
// Material ones by import, so every page looks the same.
package com.krish.subextractor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
private fun outline(enabled: Boolean, width: Dp): BorderStroke {
    val colors = MaterialTheme.colorScheme
    return BorderStroke(width, if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.2f))
}

@Composable
private fun outlined(fill: Float): ButtonColors {
    val colors = MaterialTheme.colorScheme
    return ButtonDefaults.outlinedButtonColors(
        containerColor = if (fill > 0f) colors.primary.copy(alpha = fill) else Color.Transparent,
        contentColor = colors.primary,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = colors.onSurface.copy(alpha = 0.38f),
    )
}

/** The main action of a page: a tinted fill and a strong outline. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = outlined(0.2f),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.OutlinedButton(
    onClick, modifier, enabled, shape = shape, colors = colors, border = outline(enabled, 2.dp),
    contentPadding = contentPadding, content = content,
)

@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = outlined(0f),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.OutlinedButton(
    onClick, modifier, enabled, shape = shape, colors = colors, border = outline(enabled, 1.5.dp),
    contentPadding = contentPadding, content = content,
)

@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = outlined(0.1f),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.OutlinedButton(
    onClick, modifier, enabled, shape = shape, colors = colors, border = outline(enabled, 1.5.dp),
    contentPadding = contentPadding, content = content,
)
