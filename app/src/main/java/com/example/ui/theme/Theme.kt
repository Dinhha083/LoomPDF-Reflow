package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LoomLightColorScheme = lightColorScheme(
  primary = ForestAccent,
  onPrimary = Color.White,
  primaryContainer = ForestContainer,
  onPrimaryContainer = OnForestContainer,
  secondary = TerracottaSecondary,
  onSecondary = Color.White,
  secondaryContainer = TerracottaContainer,
  onSecondaryContainer = OnTerracottaContainer,
  background = PaperCream,
  onBackground = InkCharcoal,
  surface = PaperCream,
  onSurface = InkCharcoal,
  surfaceVariant = PaperElevated,
  onSurfaceVariant = InkMuted,
  surfaceContainerLowest = PaperCard,
  surfaceContainerLow = PaperElevated,
  surfaceContainer = PaperElevated,
  surfaceContainerHigh = Color(0xFFEAE3D5),
  outline = PaperOutline,
)

private val LoomDarkColorScheme = darkColorScheme(
  primary = MintAccent,
  onPrimary = Color(0xFF062319),
  primaryContainer = MintContainer,
  onPrimaryContainer = OnMintContainer,
  secondary = Color(0xFFE68A65),
  onSecondary = Color(0xFF3A1406),
  secondaryContainer = Color(0xFF532515),
  onSecondaryContainer = Color(0xFFFFDBD0),
  background = NightCharcoal,
  onBackground = NightInk,
  surface = NightCharcoal,
  onSurface = NightInk,
  surfaceVariant = NightSurface,
  onSurfaceVariant = NightInkMuted,
  surfaceContainerLowest = Color(0xFF0E0F0E),
  surfaceContainerLow = NightSurface,
  surfaceContainer = NightCard,
  surfaceContainerHigh = Color(0xFF2B2F2B),
  outline = NightOutline,
)

@Composable
fun LoomPdfTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  dynamicColor: Boolean = false,
  content: @Composable () -> Unit,
) {
  val colorScheme = when {
    dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
      val context = LocalContext.current
      if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    darkTheme -> LoomDarkColorScheme
    else -> LoomLightColorScheme
  }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = LoomTypography,
    content = content,
  )
}
