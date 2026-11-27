package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val OpticRecAmoledColorScheme = darkColorScheme(
    primary = OpticalWhite,
    onPrimary = OnOpticalWhite,
    primaryContainer = OpticalWhiteContainer,
    onPrimaryContainer = TextPrimary,
    secondary = RecordCrimson,
    onSecondary = OnRecordCrimson,
    secondaryContainer = RecordCrimsonContainer,
    onSecondaryContainer = RecordCrimsonLight,
    tertiary = StudioEmerald,
    onTertiary = AmoledBlack,
    tertiaryContainer = StudioEmeraldContainer,
    onTertiaryContainer = StudioEmerald,
    background = AmoledBlack,
    onBackground = TextPrimary,
    surface = AmoledBlack,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = AmoledBlack,
    surfaceContainerLow = SurfacePitch,
    surfaceContainer = SurfaceCard,
    surfaceContainerHigh = SurfaceElevated,
    surfaceContainerHighest = SurfaceBright,
    outline = OutlineHairline,
    outlineVariant = OutlineSubtle,
    error = RecordCrimson,
    onError = OnRecordCrimson,
    errorContainer = RecordCrimsonContainer,
    onErrorContainer = RecordCrimsonLight
)

val OpticRecShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp)
)

@Composable
fun OpticRecTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = OpticRecAmoledColorScheme,
        typography = OpticRecTypography,
        shapes = OpticRecShapes,
        content = content
    )
}
