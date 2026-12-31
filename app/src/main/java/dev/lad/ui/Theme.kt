@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import dev.lad.data.Settings

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

@Composable
fun LadTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark =
        when (settings.theme) {
            "dark" -> true
            "light" -> false
            else -> isSystemInDarkTheme()
        }
    val accent = AccentColors[settings.accent] ?: AccentColors.getValue("violet")
    val dynamic = settings.dynamicColor && Build.VERSION.SDK_INT >= 31
    val styled =
        if (dynamic) {
            if (dark) dynamicDarkColorScheme(androidx.compose.ui.platform.LocalContext.current)
            else dynamicLightColorScheme(androidx.compose.ui.platform.LocalContext.current)
        } else coverScheme(accent, if (dark) darkColorScheme() else lightColorScheme())
    val scheme =
        if (dark && settings.pureBlack)
            styled.copy(
                surface = Color.Black,
                background = Color.Black,
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = lerp(Color.Black, styled.surfaceContainerLow, 0.55f),
                surfaceContainer = lerp(Color.Black, styled.surfaceContainer, 0.65f),
                surfaceContainerHigh = lerp(Color.Black, styled.surfaceContainerHigh, 0.72f),
                surfaceContainerHighest = lerp(Color.Black, styled.surfaceContainerHighest, 0.78f),
            )
        else styled
    val view = LocalView.current
    if (!view.isInEditMode) {
        LaunchedEffect(view, dark) {
            val window = view.context.findActivity()?.window ?: return@LaunchedEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val textResources = dev.lad.i18n.rememberLocalizedText()
    CompositionLocalProvider(
        LocalLadSettings provides settings,
        dev.lad.i18n.LocalTextResources provides textResources,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            typography = LadTypography,
            shapes =
                Shapes(
                    small = LadShapes.small,
                    medium = LadShapes.medium,
                    large = LadShapes.card,
                    extraLarge = LadShapes.hero,
                ),
            content = content,
        )
    }
}
