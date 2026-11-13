package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val BroadcastStudioColorScheme = darkColorScheme(
  primary = ElectricCyan,
  onPrimary = StudioBackground,
  primaryContainer = ElectricCyanDim,
  onPrimaryContainer = ElectricCyan,
  secondary = ConnectedEmerald,
  onSecondary = StudioBackground,
  secondaryContainer = Color(0xFF0A3628),
  onSecondaryContainer = ConnectedEmerald,
  tertiary = SignalCoral,
  onTertiary = Color.White,
  tertiaryContainer = SignalCoralDim,
  onTertiaryContainer = SignalCoral,
  background = StudioBackground,
  onBackground = TextPrimary,
  surface = StudioSurface,
  onSurface = TextPrimary,
  surfaceVariant = StudioSurfaceVariant,
  onSurfaceVariant = TextSecondary,
  outline = StudioBorder,
  error = SignalCoral,
  onError = Color.White,
)

private val StudioShapes = Shapes(
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(22.dp),
)

@Composable
fun EkranCastTheme(
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = BroadcastStudioColorScheme,
    typography = Typography,
    shapes = StudioShapes,
    content = content,
  )
}

@Composable
fun MyApplicationTheme(
  content: @Composable () -> Unit,
) {
  EkranCastTheme(content = content)
}
