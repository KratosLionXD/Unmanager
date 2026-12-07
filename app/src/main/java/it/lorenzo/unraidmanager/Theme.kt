package it.lorenzo.unraidmanager

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Colori dell'interfaccia web stock di Unraid
val UnraidRed = Color(0xFFE22828)
val UnraidOrange = Color(0xFFFF8C2F)
val UnraidBlack = Color(0xFF1C1B1B)
val UnraidGradient = Brush.horizontalGradient(listOf(UnraidRed, UnraidOrange))

private val dark = darkColorScheme(
    primary = UnraidOrange, onPrimary = UnraidBlack,
    secondary = UnraidOrange, secondaryContainer = Color(0xFF3A2A1E), onSecondaryContainer = UnraidOrange,
    background = UnraidBlack, onBackground = Color(0xFFF2F2F2),
    surface = UnraidBlack, onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF2B2A2A), onSurfaceVariant = Color(0xFFC9C7C7),
    surfaceContainerLowest = Color(0xFF181717), surfaceContainerLow = Color(0xFF222121),
    surfaceContainer = Color(0xFF262525), surfaceContainerHigh = Color(0xFF2B2A2A),
    surfaceContainerHighest = Color(0xFF262525),
    outline = Color(0xFF6B6969), outlineVariant = Color(0xFF3B3939),
)

private val light = lightColorScheme(
    primary = Color(0xFFE0641A), onPrimary = Color.White,
    secondary = Color(0xFFE0641A), secondaryContainer = Color(0xFFFFE3CC), onSecondaryContainer = UnraidBlack,
    background = Color(0xFFF2F2F2), onBackground = UnraidBlack,
    surface = Color(0xFFF2F2F2), onSurface = UnraidBlack,
    surfaceVariant = Color(0xFFE8E8E8), onSurfaceVariant = Color(0xFF4F4D4D),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
    outline = Color(0xFF9A9898), outlineVariant = Color(0xFFD6D4D4),
)

@Composable
fun UnraidTheme(isDark: Boolean, content: @Composable () -> Unit) {
    val r = RoundedCornerShape(4.dp) // angoli quasi squadrati, come nella GUI
    MaterialTheme(
        colorScheme = if (isDark) dark else light,
        shapes = Shapes(extraSmall = r, small = r, medium = r, large = r, extraLarge = RoundedCornerShape(8.dp)),
        content = content,
    )
}

/** Intestazione nera con la riga sfumata rosso-arancio sotto, come il menu di Unraid. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnraidTopBar(title: String, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    Column {
        TopAppBar(
            title = { Text(title.uppercase(), fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp) },
            navigationIcon = navigationIcon,
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = UnraidBlack, scrolledContainerColor = UnraidBlack,
                titleContentColor = Color.White, actionIconContentColor = Color.White, navigationIconContentColor = Color.White,
            ),
        )
        Box(Modifier.fillMaxWidth().height(3.dp).background(UnraidGradient))
    }
}

/** Pulsante della GUI: bordo sfumato, testo arancione maiuscolo. */
@Composable
fun UnraidButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick, modifier, enabled = enabled, shape = RoundedCornerShape(4.dp),
        border = BorderStroke(2.dp, if (enabled) UnraidGradient else Brush.horizontalGradient(listOf(Color.Gray, Color.Gray))),
    ) { Text(text.uppercase(), fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }
}
