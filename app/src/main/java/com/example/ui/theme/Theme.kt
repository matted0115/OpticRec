package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class StudioPalette(
    val amoledBlack: Color = AmoledBlack,
    val surfacePitch: Color = SurfacePitch,
    val surfaceCard: Color = SurfaceCard,
    val surfaceElevated: Color = SurfaceElevated,
    val surfaceBright: Color = SurfaceBright,
    val outlineSubtle: Color = OutlineSubtle,
    val outlineHairline: Color = OutlineHairline,
    val outlineHighlight: Color = OutlineHighlight,
    val opticalWhite: Color = OpticalWhite,
    val opticalWhiteContainer: Color = OpticalWhiteContainer,
    val onOpticalWhite: Color = OnOpticalWhite,
    val opticalCyan: Color = OpticalCyan,
    val opticalCyanContainer: Color = OpticalCyanContainer,
    val recordCrimson: Color = RecordCrimson,
    val recordCrimsonContainer: Color = RecordCrimsonContainer,
    val studioEmerald: Color = StudioEmerald,
    val studioEmeraldContainer: Color = StudioEmeraldContainer,
    val studioAmber: Color = StudioAmber,
    val studioAmberContainer: Color = StudioAmberContainer
)

val LocalStudioPalette = staticCompositionLocalOf { StudioPalette() }

object OpticRecThemeTokens {
    val palette: StudioPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalStudioPalette.current
}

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
    CompositionLocalProvider(LocalStudioPalette provides StudioPalette()) {
        MaterialTheme(
            colorScheme = OpticRecAmoledColorScheme,
            typography = OpticRecTypography,
            shapes = OpticRecShapes,
            content = content
        )
    }
}
