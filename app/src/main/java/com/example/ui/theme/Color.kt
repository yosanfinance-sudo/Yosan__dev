package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Single-accent palette: neutral greys for structure, one blue accent for anything
// tappable or selected, and green/red reserved for money in and money out.
val CobaltBlue = Color(0xFF4C8DFF)          // The one accent (dark theme)
val CobaltBluePrimary = Color(0xFF2F6FE0)   // The one accent (light theme)
val CobaltBlueDark = Color(0xFF2458B8)
val CobaltContainerDark = Color(0xFF1A2232) // Selected-state fill (dark)
val CobaltContainerLight = Color(0xFFE8F0FE)// Selected-state fill (light)
val PurplePrimary = CobaltBlue
val PurpleLight = Color(0xFFFFFFFF)
val PurpleDark = Color(0xFF0B0B0D)
val PurpleContainer = CobaltContainerDark
val EmeraldPrimary = CobaltBlue
val PunchyMint = Color(0xFF3DD68C)
val PunchyRed = Color(0xFFFF6B6B)
val PunchyAmber = Color(0xFFA1A1AA)         // Neutral: no extra hue

// Financial Semantic Colors: only money in/out keeps a hue
val IncomeGreen = Color(0xFF3DD68C)       // Money in
val ExpenseRed = Color(0xFFFF6B6B)        // Money out
val LendingIndigo = CobaltBlue            // Was purple: now the accent
val OutstandingAmber = Color(0xFFA1A1AA)  // Was amber: now neutral grey
val CompanySky = CobaltBlue               // Was cyan: now the accent
val TransferSlate = Color(0xFF8E8E93)     // Neutral grey
val FilterSelectionBlue = CobaltBlue

// Light Theme Colors
val LightBackground = Color(0xFFF2F2F7)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFE5E5EA)
val LightSurfaceContainerHigh = Color(0xFFD1D1D6)
val LightTextPrimary = Color(0xFF000000)
val LightTextSecondary = Color(0xFF6E6E73)
val LightBorder = Color(0x1F000000)
val HeroContainerBlue = Color(0xFFE5E5EA)
val HeroOnContainerNavy = Color(0xFF1C1C1E)

// Dark Theme Colors: neutral greys with no blue tint
val DarkBackground = Color(0xFF0B0B0D)
val DarkSurface = Color(0xFF141417)
val DarkSurfaceVariant = Color(0xFF1C1C20)
val DarkSurfaceContainerHigh = Color(0xFF26262A)
val DarkTextPrimary = Color(0xFFEDEDF0)
val DarkTextSecondary = Color(0xFF9B9BA3)
val DarkBorder = Color(0x1FFFFFFF)
val DarkHeroContainer = Color(0xFF141417)
val DarkHeroOnContainer = Color(0xFFEDEDF0)
