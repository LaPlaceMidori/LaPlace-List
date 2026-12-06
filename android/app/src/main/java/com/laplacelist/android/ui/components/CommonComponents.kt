package com.laplacelist.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceColorSwatchRow
import com.laplace.ui.components.LaPlaceDatePickerDialog
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceSectionHeader
import com.laplace.ui.components.LaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceTimePickerDialog
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplacelist.android.ui.theme.LPColors
import java.time.LocalDate

/**
 * Domain-specific task priority checkbox with LDS 3.0 rounded icons and dynamic tokens.
 */
@Composable
fun PriorityCheckbox(
    priority: Int,
    status: String,
    size: Dp = 20.dp,
    onToggle: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val isDone = status == "done"
    val isWontDo = status == "wontdo"
    val tint = LPColors.priorityColor(priority)
    val fill = when {
        isDone -> tokens.accent
        isWontDo -> tokens.textTertiary.copy(alpha = 0.65f)
        else -> Color.Transparent
    }
    val borderColor = when {
        isDone -> tokens.accent
        isWontDo -> tokens.textTertiary.copy(alpha = 0.65f)
        priority > 0 -> tint
        else -> tokens.textTertiary.copy(alpha = 0.60f)
    }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(1.8.dp, borderColor, CircleShape)
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center
    ) {
        if (isDone) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已完成",
                tint = tokens.onAccent,
                modifier = Modifier.size(size * 0.65f)
            )
        } else if (isWontDo) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "已放弃",
                tint = Color.White,
                modifier = Modifier.size(size * 0.60f)
            )
        }
    }
}

/**
 * Delegates to shared LDS 3.0 tonal [LaPlaceCard] (16dp corners, zero forced borders on Light/Dark/OLED).
 */
@Composable
fun LPCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    LaPlaceCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(padding),
        content = content
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceSectionHeader].
 */
@Composable
fun LPSectionTitle(
    title: String,
    trailing: @Composable (() -> Unit)? = null
) {
    LaPlaceSectionHeader(
        title = title,
        trailing = trailing
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceSegmentedBar].
 */
@Composable
fun <T> LPSegmentedBar(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    LaPlaceSegmentedBar(
        options = options,
        selected = selected,
        onSelect = onSelect,
        modifier = modifier
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceColorSwatchRow].
 */
@Composable
fun ColorSwatchRow(
    colors: List<String> = LPColors.paletteHex,
    selectedHex: String,
    onSelect: (String) -> Unit
) {
    LaPlaceColorSwatchRow(
        selectedHex = selectedHex,
        onSelect = onSelect,
        colors = colors
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceEmptyState].
 */
@Composable
fun EmptyPlaceholder(
    icon: ImageVector,
    title: String,
    subtitle: String = "",
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    LaPlaceEmptyState(
        icon = icon,
        title = title,
        subtitle = subtitle.takeIf { it.isNotBlank() },
        actionLabel = actionLabel,
        onAction = onAction
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceDatePickerDialog].
 */
@Composable
fun SimpleDatePickerDialog(
    initialDate: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit
) {
    LaPlaceDatePickerDialog(
        initialDate = initialDate,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

/**
 * Delegates to shared LDS 3.0 [LaPlaceTimePickerDialog].
 */
@Composable
fun SimpleTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int) -> Unit
) {
    LaPlaceTimePickerDialog(
        initialHour = initialHour,
        initialMinute = initialMinute,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}
