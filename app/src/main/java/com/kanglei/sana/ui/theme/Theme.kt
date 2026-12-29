package com.kanglei.sana.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val StrictCrimsonBlackScheme = darkColorScheme(
    primary = CrimsonDeep,
    onPrimary = PureBlack,
    primaryContainer = CrimsonDeep,
    onPrimaryContainer = PureBlack,
    secondary = CrimsonDeep,
    onSecondary = PureBlack,
    secondaryContainer = PureBlack,
    onSecondaryContainer = CrimsonDeep,
    tertiary = CrimsonDeep,
    onTertiary = PureBlack,
    background = PureBlack,
    onBackground = CrimsonDeep,
    surface = PureBlack,
    onSurface = CrimsonDeep,
    surfaceVariant = PureBlack,
    onSurfaceVariant = CrimsonDeep,
    surfaceContainer = PureBlack,
    surfaceContainerHigh = PureBlack,
    surfaceContainerHighest = PureBlack,
    surfaceContainerLow = PureBlack,
    surfaceContainerLowest = PureBlack,
    outline = CrimsonDeep,
    outlineVariant = CrimsonDeep,
    error = CrimsonDeep,
    onError = PureBlack,
    errorContainer = PureBlack,
    onErrorContainer = CrimsonDeep
)

private val BrutalistShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp)
)

@Composable
fun KangleiSanaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StrictCrimsonBlackScheme,
        typography = KangleiSanaTypography,
        shapes = BrutalistShapes,
        content = content
    )
}
