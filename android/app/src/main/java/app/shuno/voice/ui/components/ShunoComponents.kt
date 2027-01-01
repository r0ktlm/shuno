package app.shuno.voice.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.shuno.voice.R
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

enum class MatraMode { LIVE, PROGRESS, FLAT }

/**
 * The signature Shuno matra line (Section 11 & design/DESIGN.html):
 * - LIVE: organic moving wave responding to voice level
 * - PROGRESS: straight line from 0..progress, smoothly transitioning into a wave from progress..1
 * - FLAT: calm straight horizontal matra
 */
@Composable
fun MatraWave(
    modifier: Modifier = Modifier,
    mode: MatraMode = MatraMode.LIVE,
    color: Color = LocalShunoColors.current.red,
    amplitudeFraction: Float = 0.42f,
    progress: Float = 0f,
    strokeWidth: Dp = 4.dp,
    animate: Boolean = true,
) {
    val phase = if (animate && mode != MatraMode.FLAT) {
        val transition = rememberInfiniteTransition(label = "matra")
        val p by transition.animateFloat(
            initialValue = 0f,
            targetValue = 100f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "phase",
        )
        p
    } else {
        1.9f
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val amp = h * amplitudeFraction.coerceIn(0f, 0.48f)
        val steps = (w / 3f).toInt().coerceIn(48, 220)
        val path = Path()

        for (i in 0..steps) {
            val u = i.toFloat() / steps
            val x = u * w
            val env = when (mode) {
                MatraMode.FLAT -> 0f
                MatraMode.LIVE -> sin(PI * u).toFloat().pow(1.4f)
                MatraMode.PROGRESS -> {
                    val p = progress.coerceIn(0f, 0.99f)
                    if (u <= p) 0f
                    else {
                        val v = (u - p) / (1f - p)
                        min(1f, v * 5f) * min(1f, (1f - v) * 6f + 0.05f)
                    }
                }
            }
            val y = cy + env * amp * (
                0.6f * sin(x * 0.035f - phase * 2.5f) +
                    0.4f * sin(x * 0.06f + phase * 1.7f + 1f)
                )
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = strokeWidth.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

@Composable
fun FloatingBubbleBadge(size: Dp = 46.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(Color(0xFF0B6B52))
            .border(1.2.dp, Color.White.copy(alpha = 0.78f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_bubble_mark),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.85f),
        )
    }
}

@Composable
fun ShunoSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val c = LocalShunoColors.current
    val trackColor = if (checked) c.green else c.line
    val thumbColor = if (checked) c.onGreen else c.surface
    Box(
        modifier = Modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(trackColor)
            .then(
                if (!checked) Modifier.border(1.5.dp, c.soft, RoundedCornerShape(15.dp)) else Modifier
            )
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) },
    ) {
        Box(
            modifier = Modifier
                .offset(x = if (checked) 24.dp else 4.dp, y = 4.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

@Composable
fun ShunoRadio(selected: Boolean) {
    val c = LocalShunoColors.current
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 7.dp else 2.dp,
                color = if (selected) c.green else c.soft,
                shape = CircleShape,
            ),
    )
}

@Composable
fun ShunoSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalShunoColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.tint)
            .padding(4.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (selected) c.surface else Color.Transparent)
                    .clickable { onSelect(idx) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontFamily = NotoSansBengali,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) c.ink else c.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun ShunoPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    small: Boolean = false,
) {
    val c = LocalShunoColors.current
    Box(
        modifier = modifier
            .then(if (small) Modifier else Modifier.fillMaxWidth())
            .height(if (small) 40.dp else 52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(if (enabled) c.green else c.green.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (small) 18.dp else 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontFamily = NotoSansBengali,
            fontSize = if (small) 14.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.onGreen,
            maxLines = 1,
        )
    }
}

@Composable
fun ShunoOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
) {
    val c = LocalShunoColors.current
    Box(
        modifier = modifier
            .then(if (small) Modifier else Modifier.fillMaxWidth())
            .height(if (small) 40.dp else 52.dp)
            .clip(RoundedCornerShape(26.dp))
            .border(1.5.dp, c.green, RoundedCornerShape(26.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = if (small) 18.dp else 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontFamily = NotoSansBengali,
            fontSize = if (small) 14.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.green,
            maxLines = 1,
        )
    }
}

@Composable
fun ShunoTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalShunoColors.current.green,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontFamily = NotoSansBengali,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }
}

@Composable
fun ShunoIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = LocalShunoColors.current.ink,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
fun ShunoAppBar(
    title: String,
    onBack: (() -> Unit)? = null,
    backIcon: ImageVector = ShunoIcons.Back,
    titleColor: Color = LocalShunoColors.current.ink,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = LocalShunoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            ShunoIconButton(icon = backIcon, contentDescription = "Back", onClick = onBack, tint = c.ink)
        }
        Text(
            text = title,
            fontFamily = AnekBangla,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
        )
        actions()
    }
}

@Composable
fun ShunoSectionLabel(text: String) {
    val c = LocalShunoColors.current
    Text(
        text = text,
        fontFamily = NotoSansBengali,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        color = c.soft,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp),
    )
}

@Composable
fun ShunoDivider() {
    HorizontalDivider(thickness = 1.dp, color = LocalShunoColors.current.line)
}

@Composable
fun ShunoListRow(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color = LocalShunoColors.current.soft,
    leadingIcon: ImageVector? = null,
    leadingTint: Color = LocalShunoColors.current.soft,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
) {
    val c = LocalShunoColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = leadingTint,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = NotoSansBengali,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    color = c.ink,
                )
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        fontFamily = NotoSansBengali,
                        fontSize = 14.sp,
                        color = subtitleColor,
                    )
                }
            }
            trailing?.invoke()
        }
        if (showDivider) ShunoDivider()
    }
}
