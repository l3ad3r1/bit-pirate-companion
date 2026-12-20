package io.github.bitpirate.companion

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xff006b5e), onPrimary = Color.White,
    primaryContainer = Color(0xffa3f2df), onPrimaryContainer = Color(0xff002019),
    secondary = Color(0xff45665e), secondaryContainer = Color(0xffc8e9df),
    tertiary = Color(0xff52618b), background = Color(0xfff5faf7),
    surface = Color(0xfff5faf7), surfaceVariant = Color(0xffdce5e0)
)
private val Dark = darkColorScheme(
    primary = Color(0xff83d5c2), onPrimary = Color(0xff00382f),
    primaryContainer = Color(0xff005044), onPrimaryContainer = Color(0xffa1f2dd),
    secondary = Color(0xffaccdc3), secondaryContainer = Color(0xff304e46),
    tertiary = Color(0xffb8c8f6), background = Color(0xff101815),
    surface = Color(0xff101815), surfaceVariant = Color(0xff414944)
)

private val Roboto = FontFamily(
    Font(R.font.roboto_variable, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.roboto_variable, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.roboto_variable, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.roboto_variable, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

private val WorkbenchTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Roboto),
        displayMedium = displayMedium.copy(fontFamily = Roboto),
        displaySmall = displaySmall.copy(fontFamily = Roboto),
        headlineLarge = headlineLarge.copy(fontFamily = Roboto),
        headlineMedium = headlineMedium.copy(fontFamily = Roboto),
        headlineSmall = headlineSmall.copy(fontFamily = Roboto),
        titleLarge = titleLarge.copy(fontFamily = Roboto),
        titleMedium = titleMedium.copy(fontFamily = Roboto),
        titleSmall = titleSmall.copy(fontFamily = Roboto),
        bodyLarge = bodyLarge.copy(fontFamily = Roboto),
        bodyMedium = bodyMedium.copy(fontFamily = Roboto),
        bodySmall = bodySmall.copy(fontFamily = Roboto),
        labelLarge = labelLarge.copy(fontFamily = Roboto),
        labelMedium = labelMedium.copy(fontFamily = Roboto),
        labelSmall = labelSmall.copy(fontFamily = Roboto)
    )
}

@Composable
internal fun WorkbenchTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) Dark else Light
    MaterialTheme(colorScheme = colors, typography = WorkbenchTypography, content = content)
}
