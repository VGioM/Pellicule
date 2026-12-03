package app.pellicule.ui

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

private val LightFallback = lightColorScheme(
    primary = Color(0xFFC2452F), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD3), onPrimaryContainer = Color(0xFF3E0500),
    secondaryContainer = Color(0xFFE0E1F9), surface = Color(0xFFFBF8FF), background = Color(0xFFFBF8FF),
    surfaceContainer = Color(0xFFEFEDF7), surfaceContainerHigh = Color(0xFFE9E7F1), surfaceContainerLow = Color(0xFFF5F2FC),
)
private val DarkFallback = darkColorScheme(
    primary = Color(0xFFFFB4A6), onPrimary = Color(0xFF611205),
    primaryContainer = Color(0xFF842718), onPrimaryContainer = Color(0xFFFFDAD3),
    secondaryContainer = Color(0xFF424659), surface = Color(0xFF121318), background = Color(0xFF121318),
    surfaceContainer = Color(0xFF1F1F25), surfaceContainerHigh = Color(0xFF292A2F), surfaceContainerLow = Color(0xFF1B1B21),
)

/** Couleurs Material You (celles du fond d'écran) si possible, sinon un corail ; clair ou sombre selon le système. */
@Composable
fun PelliculeTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkFallback
        else -> LightFallback
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

