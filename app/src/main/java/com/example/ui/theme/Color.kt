package com.example.ui.theme

import androidx.compose.ui.graphics.Color

val StudioBackground = Color(0xFF0B0F17)
val StudioSurface = Color(0xFF131A26)
val StudioSurfaceVariant = Color(0xFF1C2638)
val StudioBorder = Color(0xFF2A3952)

val ElectricCyan = Color(0xFF00E5FF)
val ElectricCyanDim = Color(0xFF003842)
val SignalCoral = Color(0xFFFF3B5C)
val SignalCoralDim = Color(0xFF47101C)
val ConnectedEmerald = Color(0xFF10B981)
val WarningAmber = Color(0xFFF59E0B)

val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

data class InkSwatch(
  val name: String,
  val hex: String,
  val color: Color,
)

val StudioInkPalette = listOf(
  // Tahtadaki arac cubugunun renkleriyle ayni (resources/ekrancast/ink_popovers.html).
  InkSwatch("Kırmızı", "#DC2626", Color(0xFFDC2626)),
  InkSwatch("Mavi", "#1D4ED8", Color(0xFF1D4ED8)),
  InkSwatch("Yeşil", "#16A34A", Color(0xFF16A34A)),
  InkSwatch("Sarı", "#FACC15", Color(0xFFFACC15)),
  InkSwatch("Turuncu", "#F97316", Color(0xFFF97316)),
  InkSwatch("Mor", "#9333EA", Color(0xFF9333EA)),
  InkSwatch("Siyah", "#111827", Color(0xFF111827)),
  InkSwatch("Beyaz", "#FFFFFF", Color(0xFFFFFFFF)),
)
