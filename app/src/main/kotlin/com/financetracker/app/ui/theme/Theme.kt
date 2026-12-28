package com.financetracker.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class SemanticColors(
    val debit: Color,
    val debitContainer: Color,
    val credit: Color,
    val creditContainer: Color,
    val investment: Color,
    val investmentContainer: Color,
    val transfer: Color,
    val transferContainer: Color,
    val review: Color,
    val reviewContainer: Color,
    val card: Color,
    val subtleText: Color,
)

private val LightSemanticColors = SemanticColors(
    debit = DebitRedLight,
    debitContainer = DebitContainerLight,
    credit = CreditGreenLight,
    creditContainer = CreditContainerLight,
    investment = InvestmentIndigoLight,
    investmentContainer = InvestmentContainerLight,
    transfer = TransferBlueLight,
    transferContainer = TransferContainerLight,
    review = AmberTertiary,
    reviewContainer = AmberContainer,
    card = LightSurfaceCard,
    subtleText = LightTextSecondary,
)

private val DarkSemanticColors = SemanticColors(
    debit = DebitRedDark,
    debitContainer = DebitContainerDark,
    credit = CreditGreenDark,
    creditContainer = CreditContainerDark,
    investment = InvestmentIndigoDark,
    investmentContainer = InvestmentContainerDark,
    transfer = TransferBlueDark,
    transferContainer = TransferContainerDark,
    review = DarkAmberTertiary,
    reviewContainer = DarkAmberContainer,
    card = DarkSurfaceCard,
    subtleText = DarkTextSecondary,
)

val LocalSemanticColors = staticCompositionLocalOf { LightSemanticColors }

private val LightColorScheme = lightColorScheme(
    primary = EmeraldPrimary,
    onPrimary = EmeraldOnPrimary,
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = EmeraldOnContainer,
    secondary = SlateSecondary,
    onSecondary = SlateOnSecondary,
    secondaryContainer = SlateContainer,
    onSecondaryContainer = SlateOnContainer,
    tertiary = AmberTertiary,
    onTertiary = AmberOnTertiary,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberOnContainer,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLow = LightSurfaceCard,
    surfaceContainer = LightSurfaceCard,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = DebitRedLight,
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkEmeraldPrimary,
    onPrimary = DarkEmeraldOnPrimary,
    primaryContainer = DarkEmeraldContainer,
    onPrimaryContainer = DarkEmeraldOnContainer,
    secondary = DarkSlateSecondary,
    onSecondary = DarkSlateOnSecondary,
    secondaryContainer = DarkSlateContainer,
    onSecondaryContainer = DarkSlateOnContainer,
    tertiary = DarkAmberTertiary,
    onTertiary = DarkAmberOnTertiary,
    tertiaryContainer = DarkAmberContainer,
    onTertiaryContainer = DarkAmberOnContainer,
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLow = DarkSurfaceCard,
    surfaceContainer = DarkSurfaceCard,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DebitRedDark,
)

private val FinanceShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

object FinanceTheme {
    val semantic: SemanticColors
        @Composable
        get() = LocalSemanticColors.current
}

@Composable
fun FinanceTrackerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val semantic = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalSemanticColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FinanceTypography,
            shapes = FinanceShapes,
            content = content,
        )
    }
}
