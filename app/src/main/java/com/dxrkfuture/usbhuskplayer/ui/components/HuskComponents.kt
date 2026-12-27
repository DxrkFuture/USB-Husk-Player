package com.dxrkfuture.usbhuskplayer.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.ui.theme.AppearanceSettings
import com.dxrkfuture.usbhuskplayer.ui.theme.BackgroundPreset
import com.dxrkfuture.usbhuskplayer.ui.theme.CoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.CustomBgSource
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme

/**
 * Ultra-thin 0.5dp hairline divider with 8% alpha for airy separation without heavy cards.
 */
@Composable
fun HairlineDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
    color: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
) {
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent, end = endIndent),
        thickness = 0.5.dp,
        color = color
    )
}

/**
 * Large minimalist screen header (28sp-32sp Bold) inspired by Apple Music / Flowy.
 */
@Composable
fun HuskScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = trailing
            )
        }
    }
}

/**
 * Clean 13sp section header without heavy chrome.
 */
@Composable
fun HuskSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp
        ),
        color = if (accent) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp)
    )
}

/**
 * Compact, airy pill button for Library categories & filters.
 */
@Composable
fun HuskPill(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
        animationSpec = tween(180),
        label = "pillBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(180),
        label = "pillContent"
    )

    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interactionSource, pressedScale = 0.96f)

    Surface(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        shape = CircleShape,
        color = bgColor
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                modifier = Modifier.padding(
                    horizontal = 14.dp,
                    vertical = 8.dp
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (leadingIcon != null) leadingIcon()
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (trailingIcon != null) trailingIcon()
            }
        }
    }
}

/**
 * Returns animated scale factor (down to [pressedScale] while pressed) using spring physics.
 */
@Composable
fun rememberPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.95f
): Float {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pressScale"
    )
    return scale
}

/**
 * Modifier adding a subtle 0.95f tactile press-scale animation to any clickable element.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.95f
): Modifier = composed {
    val scale = rememberPressScale(interactionSource, pressedScale)
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Tactile icon button with spring scale-down on press.
 */
@Composable
fun PressableIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pressedScale: Float = 0.92f,
    containerColor: Color = Color.Transparent,
    contentColor: Color = LocalContentColor.current,
    content: @Composable BoxScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interactionSource, pressedScale = if (enabled) pressedScale else 1f)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(containerColor)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(bounded = true),
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/**
 * Clean text-only tab with a subtle short accent bar when selected (no pill borders).
 */
@Composable
fun HuskTextTab(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    textSize: TextUnit = 14.5.sp,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    val textColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onBackground
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.60f),
        animationSpec = tween(180),
        label = "textTabColor"
    )
    val indicatorWidth by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(200),
        label = "textTabIndicator"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .pressScale(interactionSource, pressedScale = 0.96f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 6.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CompositionLocalProvider(LocalContentColor provides textColor) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (leadingIcon != null) leadingIcon()
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = textSize),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (trailingIcon != null) trailingIcon()
            }
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .width(18.dp)
                .height(2.5.dp)
                .graphicsLayer {
                    scaleX = indicatorWidth
                    alpha = indicatorWidth
                }
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

/**
 * Global adaptive background layer shared behind all main screens.
 */
@Composable
fun AppBackdropLayer(
    appearance: AppearanceSettings,
    coverPalette: CoverPalette,
    blurredCover: ImageBitmap?,
    hasTrack: Boolean,
    modifier: Modifier = Modifier
) {
    val baseBg = MaterialTheme.colorScheme.background
    val isDark = LocalIsDarkTheme.current

    if (appearance.backgroundPreset == BackgroundPreset.CLEAN) return

    val useTintOnly = appearance.backgroundPreset == BackgroundPreset.TINT ||
        (appearance.backgroundPreset == BackgroundPreset.CUSTOM &&
            appearance.customSource == CustomBgSource.COVER_TINT)
    val useBlur = appearance.backgroundPreset == BackgroundPreset.AMBIENT_BLUR ||
        (appearance.backgroundPreset == BackgroundPreset.CUSTOM &&
            appearance.customSource == CustomBgSource.COVER_BLUR)
    val useSolidCustom = appearance.backgroundPreset == BackgroundPreset.CUSTOM &&
        appearance.customSource == CustomBgSource.SOLID_COLOR

    Box(modifier = modifier) {
        when {
            useBlur && hasTrack && blurredCover != null -> {
                val blurAlpha = if (appearance.backgroundPreset == BackgroundPreset.CUSTOM) {
                    appearance.customIntensity
                } else {
                    if (isDark) 0.28f else 0.15f
                }
                val dimAlpha = if (appearance.backgroundPreset == BackgroundPreset.CUSTOM) {
                    appearance.customDim
                } else {
                    if (isDark) 0.68f else 0.82f
                }
                Crossfade(
                    targetState = blurredCover,
                    animationSpec = tween(360),
                    label = "globalBlurBackdrop",
                    modifier = Modifier.fillMaxSize()
                ) { img ->
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = blurAlpha },
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to baseBg.copy(alpha = (dimAlpha * 0.85f).coerceIn(0f, 0.96f)),
                                    0.45f to baseBg.copy(alpha = dimAlpha),
                                    1.0f to baseBg.copy(alpha = (dimAlpha + 0.22f).coerceIn(0f, 0.98f))
                                )
                            )
                        )
                )
            }

            useSolidCustom -> {
                val chosen = Color(appearance.customColorArgb)
                val top = lerp(baseBg, chosen, appearance.customIntensity * (if (isDark) 0.75f else 0.45f))
                val mid = lerp(baseBg, chosen, appearance.customIntensity * (if (isDark) 0.40f else 0.22f))
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(top, mid, baseBg)))
                        .background(baseBg.copy(alpha = appearance.customDim))
                )
            }

            useTintOnly || useBlur -> {
                val intensity = if (appearance.backgroundPreset == BackgroundPreset.CUSTOM) {
                    appearance.customIntensity
                } else {
                    if (isDark) 0.44f else 0.18f
                }
                val dim = if (appearance.backgroundPreset == BackgroundPreset.CUSTOM) {
                    appearance.customDim
                } else {
                    0f
                }
                val topTarget = if (isDark) coverPalette.primaryBg else coverPalette.accent
                val midTarget = if (isDark) coverPalette.secondaryBg else coverPalette.primaryBg
                val top = if (hasTrack) lerp(baseBg, topTarget, intensity) else baseBg
                val mid = if (hasTrack) lerp(baseBg, midTarget, intensity * 0.65f) else baseBg
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(top, mid, baseBg)))
                        .then(if (dim > 0f) Modifier.background(baseBg.copy(alpha = dim)) else Modifier)
                )
            }
        }
    }
}
