package com.dincer552.hattrickssh

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object StoreColors {
    val Background = Color(0xFF060A0F)
    val BackgroundGlow = Color(0xFF0D232E)
    val Surface = Color(0xFF0E1520)
    val SurfaceElevated = Color(0xFF141E2C)
    val SurfaceMuted = Color(0xFF1A2535)
    val Border = Color(0xFF1E2D40)
    val BorderStrong = Color(0xFF2B3F57)

    // Güncel / Kuruldu / Hazır: Yeşil
    val Emerald = Color(0xFF2EE88A)
    val EmeraldPressed = Color(0xFF1CC772)
    val EmeraldSoft = Color(0xFF0F2B1F)
    val OnEmerald = Color(0xFF04140B)

    // Kuruluyor / Kurulum onayı bekleniyor: Turuncu
    val Orange = Color(0xFFFF9F43)
    val OrangeSoft = Color(0xFF2F1D0E)
    val OnOrange = Color(0xFF231203)

    // Kuyruk / Uyarı / İptal: Amber
    val Amber = Color(0xFFFFCA5C)
    val AmberSoft = Color(0xFF2E230F)
    val OnAmber = Color(0xFF221602)

    // İndiriliyor / Güncelleme mevcut: Mavi
    val Sky = Color(0xFF4DA6FF)
    val SkySoft = Color(0xFF10243A)
    val OnSky = Color(0xFF031426)

    // Hata: Kırmızı
    val Error = Color(0xFFFF5C6C)
    val ErrorSoft = Color(0xFF311419)

    val TextPrimary = Color(0xFFF3F7FC)
    val TextSecondary = Color(0xFF9EB0C5)
    val TextTertiary = Color(0xFF6B7F96)
}

val PlusJakartaSansFontFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val JetBrainsMonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium)
)

private val StoreDarkColorScheme = darkColorScheme(
    primary = StoreColors.Emerald,
    onPrimary = StoreColors.OnEmerald,
    primaryContainer = StoreColors.EmeraldSoft,
    onPrimaryContainer = StoreColors.Emerald,
    secondary = StoreColors.Sky,
    onSecondary = StoreColors.OnSky,
    secondaryContainer = StoreColors.SkySoft,
    onSecondaryContainer = StoreColors.Sky,
    tertiary = StoreColors.Orange,
    onTertiary = StoreColors.OnOrange,
    tertiaryContainer = StoreColors.OrangeSoft,
    onTertiaryContainer = StoreColors.Orange,
    background = StoreColors.Background,
    onBackground = StoreColors.TextPrimary,
    surface = StoreColors.Surface,
    onSurface = StoreColors.TextPrimary,
    surfaceVariant = StoreColors.SurfaceElevated,
    onSurfaceVariant = StoreColors.TextSecondary,
    outline = StoreColors.Border,
    outlineVariant = StoreColors.Border,
    error = StoreColors.Error,
    onError = Color(0xFF2B070B),
    errorContainer = StoreColors.ErrorSoft,
    onErrorContainer = StoreColors.Error
)

private val StoreTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.25).sp
    ),
    titleMedium = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp
    ),
    labelMedium = TextStyle(
        fontFamily = PlusJakartaSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.1.sp
    )
)

private val StoreShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MyAppStoreTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StoreDarkColorScheme,
        typography = StoreTypography,
        shapes = StoreShapes,
        content = content
    )
}
