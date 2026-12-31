package ofc.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val Felt = Color(0xFF0E3B2E)
    val FeltDark = Color(0xFF0A2C22)
    val FeltLight = Color(0xFF17513F)
    val Slot = Color(0x33FFFFFF)
    val Gold = Color(0xFFE8B84A)
    val Cream = Color(0xFFF4F1E8)
    val Muted = Color(0xFFA9C2B8)
    val Win = Color(0xFF6FD08C)
    val Lose = Color(0xFFF08A7B)
    val CardFace = Color(0xFFFBFAF6)
    val CardBack = Color(0xFF28476E)
    val Spade = Color(0xFF1B1B1F)
    val Heart = Color(0xFFC62828)
    val Diamond = Color(0xFF1558B0)
    val Club = Color(0xFF1B7A3A)
}

@Composable
fun OfcTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Gold,
            onPrimary = Color(0xFF2A1F00),
            secondary = Palette.Muted,
            background = Palette.Felt,
            onBackground = Palette.Cream,
            surface = Palette.FeltDark,
            onSurface = Palette.Cream,
            surfaceVariant = Palette.FeltLight,
            onSurfaceVariant = Palette.Muted,
            surfaceContainerHigh = Palette.FeltLight,
        ),
        content = content,
    )
}
