package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Circular raised/translucent Back button with a 48dp touch target and subtle border. */
@Composable
internal fun SubpageBackButton(
    label: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int = R.drawable.oh_arrow_left,
    overMedia: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val fill = phoneRaised.copy(alpha = if (overMedia) 0.84f else 0.94f)
    val edge = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (overMedia) 0.78f else 0.65f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = label
                text = AnnotatedString(label)
            }
    ) {
        Box(
            Modifier
                .size(42.dp)
                .background(fill, CircleShape)
                .border(1.dp, edge, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = lettering)
        }
    }
}

/** Circular icon button with subtle surface fill, border, and crisp active accent state. */
@Composable
internal fun SubpageCircleButton(
    label: String,
    @DrawableRes icon: Int,
    raised: Boolean = true,
    active: Boolean? = null,
    overMedia: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    click: () -> Unit
) {
    val isSelected = active == true
    val plainOverflow = !raised && !overMedia && icon == R.drawable.oh_ellipsis_vertical
    val fill = when {
        plainOverflow -> Color.Transparent
        isSelected -> actionFill
        raised -> phoneRaised.copy(alpha = if (overMedia) 0.84f else 0.96f)
        else -> phoneRaised.copy(alpha = 0.42f)
    }
    val edge = when {
        plainOverflow -> Color.Transparent
        isSelected -> LocalRolePalette.current?.actionEdge?.let(::rgb) ?: actionFill
        raised -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (overMedia) 0.78f else 0.65f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)
    }
    val tint = when {
        plainOverflow && isSelected -> lime
        isSelected -> actionInk
        raised -> lettering
        else -> muted
    }
    IconButton(
        onClick = click,
        enabled = enabled,
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = label
                text = AnnotatedString(label)
                if (active != null) selected = active
            }
    ) {
        Box(
            Modifier
                .size(42.dp)
                .background(fill, CircleShape)
                .border(1.dp, edge, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = tint)
        }
    }
}

/** Pill toggle/action control with surface fill, subtle border, and crisp active accent treatment. */
@Composable
internal fun SubpagePillButton(
    label: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    trailingText: String? = null,
    active: Boolean? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isSelected = active == true
    val fill = if (isSelected) actionFill else phoneRaised
    val inkColor = if (isSelected) actionInk else lettering
    val edge = if (isSelected) LocalRolePalette.current?.actionEdge?.let(::rgb) ?: actionFill
    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.68f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = fill,
        contentColor = inkColor,
        border = BorderStroke(1.dp, edge),
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .semantics {
                if (active != null) selected = active
            }
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(16.dp), tint = inkColor)
            }
            Text(
                label,
                color = inkColor,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!trailingText.isNullOrBlank()) {
                Text(
                    trailingText,
                    color = inkColor,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/** Reusable phone/tablet sub-page header with Back button, context eyebrow, bold title, and trailing tools. */
@Composable
internal fun SubpageHeader(
    title: String,
    backLabel: String,
    back: () -> Unit,
    eyebrow: String? = null,
    subtitle: String? = null,
    @DrawableRes backIcon: Int = R.drawable.oh_arrow_left,
    showBack: Boolean = true,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (showBack) {
            SubpageBackButton(backLabel, back, icon = backIcon)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (!eyebrow.isNullOrBlank()) {
                Text(
                    eyebrow.uppercase(),
                    color = muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                title,
                Modifier.semantics { heading() },
                color = lettering,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = trailing
        )
    }
}

@Composable
internal fun Modifier.hideWhileSelecting(): Modifier {
    val choosing = LocalSelectingCell.current
    return alpha(if (choosing) 0f else 1f)
}
