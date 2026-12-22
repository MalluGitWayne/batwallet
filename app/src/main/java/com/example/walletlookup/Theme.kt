package com.example.walletlookup

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The one place for Batwallet's look: colours, text sizes, spacing, corners, and the pieces every screen is built from.

/** The neutral background, the panel one step lighter than it, and grey for secondary text. */
data class Palette(
    val background: Color,
    val panel: Color,
    val muted: Color,
    val isLight: Boolean,
    val black: Boolean = false,
)

val DarkPalette = Palette(Color(0xFF111113), Color(0xFF1E1E21), Color(0xFF98989F), isLight = false)
val OledPalette = Palette(Color(0xFF000000), Color(0xFF161618), Color(0xFF98989F), isLight = false, black = true)
val LightPalette = Palette(Color(0xFFF2F2F7), Color(0xFFFFFFFF), Color(0xFF66666B), isLight = true)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

/** Batwallet's gold, the only accent: the fill of the main button, with dark text on it, in every theme. */
val Gold = Color(0xFFFFC83D)
val OnGold = Color(0xFF1C1400)

/** The gold for links and the chosen tab: a deeper shade in Light, where the bright one can't be read. */
fun goldText(light: Boolean) = if (light) Color(0xFF805500) else Gold

/**
 * Colours that mean something, never used as decoration. Red and orange are for warnings (red also for money going
 * out or down), green for money in and passed checks. Orange, not amber, so a caution never looks like the accent.
 */
fun positiveOn(light: Boolean) = if (light) Color(0xFF1A7A32) else Color(0xFF30D158)
fun negativeOn(light: Boolean) = if (light) Color(0xFFD70015) else Color(0xFFFF6961)
fun cautionOn(light: Boolean) = if (light) Color(0xFFB54708) else Color(0xFFFF9230)

/** The solid red of a "Don't send" banner; its text is white. The same in every theme, so it's always recognised. */
val DangerFill = Color(0xFFC80014)

val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
val InGreen: Color @Composable @ReadOnlyComposable get() = positiveOn(LocalPalette.current.isLight)
val OutRed: Color @Composable @ReadOnlyComposable get() = negativeOn(LocalPalette.current.isLight)
val Caution: Color @Composable @ReadOnlyComposable get() = cautionOn(LocalPalette.current.isLight)

/** Spacing: steps of 8 (4 for fine details). */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
}

/** Corners: small (controls), medium (buttons, tiles), large (panels). */
object Radius {
    val s = RoundedCornerShape(8.dp)
    val m = RoundedCornerShape(12.dp)
    val l = RoundedCornerShape(20.dp)
}

/** The smallest thing you can tap is this tall and wide. */
val TapSize = 48.dp

/** Pages don't stretch past this on tablets and in landscape. */
val PageWidth = 640.dp

private fun schemeFor(p: Palette): ColorScheme {
    val gold = goldText(p.isLight)
    val ink = if (p.isLight) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val fill = if (p.isLight) Color(0xFFE5E5EA) else if (p.black) Color(0xFF1C1C1E) else Color(0xFF2C2C2E)
    val base = if (p.isLight) lightColorScheme() else darkColorScheme()
    return base.copy(
        primary = gold, onPrimary = if (p.isLight) Color.White else OnGold,
        primaryContainer = fill, onPrimaryContainer = ink,
        secondary = ink, onSecondary = p.background, secondaryContainer = fill, onSecondaryContainer = ink,
        tertiary = gold,
        background = p.background, onBackground = ink, surface = p.background, onSurface = ink,
        surfaceVariant = fill, onSurfaceVariant = p.muted,
        // Cards (Material's default card colour is surfaceContainerHighest) and groups are the panels.
        surfaceContainerLowest = if (p.isLight) Color.White else p.background,
        surfaceContainerLow = if (p.isLight) Color(0xFFF9F9FB) else if (p.black) Color(0xFF0A0A0B) else Color(0xFF161618),
        surfaceContainer = p.panel, surfaceContainerHigh = p.panel, surfaceContainerHighest = p.panel,
        outline = if (p.isLight) Color(0xFF8E8E93) else Color(0xFF6E6E73),
        outlineVariant = if (p.isLight) Color(0xFFE5E5EA) else Color(0xFF2C2C2E),
        inverseSurface = if (p.isLight) Color(0xFF2C2C2E) else Color(0xFF3A3A3C), inverseOnSurface = Color.White, inversePrimary = Gold,
        error = negativeOn(p.isLight),
        errorContainer = DangerFill, onErrorContainer = Color.White,
    )
}

/** System follows the phone's dark mode (Dark or Light). */
@Composable
fun paletteFor(mode: ThemeMode): Palette = when (mode) {
    ThemeMode.DIM -> DarkPalette
    ThemeMode.DARK -> OledPalette
    ThemeMode.LIGHT -> LightPalette
    ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkPalette else LightPalette
}

/**
 * Six text sizes, in the phone's own font: 34 amounts, 28 page titles, 20 headings, 17 body, 15 secondary, 13 captions.
 * Material's many styles all map onto these.
 */
private val BatType: Typography = run {
    fun size(sp: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontFamily = FontFamily.Default, fontSize = sp.sp, lineHeight = line.sp, fontWeight = weight)
    val amount = size(34, 41, FontWeight.Bold)
    val title = size(28, 34, FontWeight.Bold)
    val heading = size(20, 25, FontWeight.SemiBold)
    val body = size(17, 22)
    val second = size(15, 20)
    val caption = size(13, 18)
    Typography(
        displayLarge = amount, displayMedium = amount, displaySmall = amount,
        headlineLarge = title, headlineMedium = title, headlineSmall = heading,
        titleLarge = heading, titleMedium = body.copy(fontWeight = FontWeight.SemiBold), titleSmall = second.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = body, bodyMedium = second, bodySmall = caption,
        labelLarge = second.copy(fontWeight = FontWeight.Medium), labelMedium = caption, labelSmall = caption,
    )
}

private val BatShapes = Shapes(extraSmall = Radius.s, small = Radius.s, medium = Radius.l, large = Radius.l, extraLarge = Radius.l)

@Composable
fun BatTheme(palette: Palette, content: @Composable () -> Unit) {
    val scheme = remember(palette) { schemeFor(palette) }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = scheme, typography = BatType, shapes = BatShapes, content = content)
    }
}

/** One of the app's line icons (Lucide). [label] is read out by screen readers; null when the text next to it says it. */
@Composable
fun BatIcon(@DrawableRes id: Int, label: String? = null, modifier: Modifier = Modifier, size: Dp = 20.dp, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), contentDescription = label?.let { tr(it) }, modifier = modifier.size(size), tint = tint)
}

/** The screen's one main button: solid gold. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null,
    onLongClick: (() -> Unit)? = null, enabled: Boolean = true) {
    val ink = if (enabled) OnGold else Muted
    Row(
        modifier.heightIn(min = 52.dp).clip(Radius.m).background(if (enabled) Gold else MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick != null) tr("More") else null)
            .padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            BatIcon(icon, tint = ink)
            Spacer(Modifier.width(Space.s))
        }
        Text(text, color = ink, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

/** A square neutral button with just an icon; [label] is what a screen reader says. */
@Composable
fun IconTileButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.width(52.dp).heightIn(min = 52.dp).clip(Radius.m).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { BatIcon(icon, label, size = 22.dp, tint = MaterialTheme.colorScheme.onSurface) }
}

/** A quiet neutral button: icon over a short label (History, QR, Share). */
@Composable
fun ActionTile(@DrawableRes icon: Int, text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.heightIn(min = 64.dp).clip(Radius.m).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.xs, vertical = Space.s),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
    ) {
        BatIcon(icon, tint = MaterialTheme.colorScheme.onSurface)
        Text(text, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 2)
    }
}

/** One quiet line with a gold action at its end ("No backup yet · Export"). */
@Composable
fun QuietLine(text: String, action: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = TapSize).clip(Radius.s).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f), translate = false)
        Spacer(Modifier.width(Space.s))
        Text(action, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** How serious a [Notice] is. */
enum class Tone { Danger, Caution, Good, Neutral }

/**
 * What to know about an address. Danger is a solid red banner with white text that looks like nothing else in the
 * app; a caution is orange; the rest are plain panels. Icon and words always say it too, never colour alone.
 */
@Composable
fun Notice(
    tone: Tone,
    title: String,
    text: String? = null,
    @DrawableRes icon: Int = when (tone) {
        Tone.Danger -> R.drawable.ic_octagon_x
        Tone.Caution -> R.drawable.ic_triangle_alert
        Tone.Good -> R.drawable.ic_shield_check
        Tone.Neutral -> R.drawable.ic_info
    },
    busy: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val panel = MaterialTheme.colorScheme.surfaceContainer
    val ink = if (tone == Tone.Danger) Color.White else MaterialTheme.colorScheme.onSurface
    val mark = when (tone) { Tone.Danger -> Color.White; Tone.Caution -> Caution; Tone.Good -> InGreen; Tone.Neutral -> Muted }
    val back = when (tone) { Tone.Danger -> DangerFill; Tone.Caution -> Caution.copy(alpha = 0.16f).compositeOver(panel); else -> panel }
    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(
            Modifier.fillMaxWidth().clip(Radius.l).background(back)
                .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
                .padding(Space.m),
        ) {
            Row(
                // Read out as soon as a danger appears, without waiting for the screen reader to reach it.
                Modifier.semantics(mergeDescendants = true) { if (tone == Tone.Danger) liveRegion = LiveRegionMode.Assertive },
                verticalAlignment = if (text == null) Alignment.CenterVertically else Alignment.Top,
            ) {
                if (busy) BatSpinner(size = 24.dp, color = mark)
                else BatIcon(icon, size = if (tone == Tone.Danger) 28.dp else 24.dp, tint = mark)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = if (tone == Tone.Danger) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
                    if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Space.xs),
                        color = if (tone == Tone.Neutral || tone == Tone.Good) Muted else ink)
                }
            }
            content?.invoke(this)
        }
    }
}

/** Side margins that keep a page a readable column in the middle of a tablet or a phone held sideways. */
fun pageSide(width: Dp): Dp = maxOf(Space.m, (width - PageWidth) / 2)

/** The top of a page you came to: where Back leads on the left, what you can do on the right. */
@Composable
fun BackRow(label: String, onBack: () -> Unit, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.heightIn(min = TapSize).clip(Radius.s).clickable(role = Role.Button, onClick = onBack).padding(end = Space.s),
            verticalAlignment = Alignment.CenterVertically) {
            BatIcon(R.drawable.ic_chevron_left, size = 24.dp, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.offset(x = (-6).dp)) // its line sits on the page's left edge
            Text(label, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/** An icon on its own that you can tap; [label] is what a screen reader says. */
@Composable
fun IconAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit, tint: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(TapSize)) { BatIcon(icon, label, size = 22.dp, tint = if (enabled) tint else tint.copy(alpha = 0.38f)) }
}

/** A rounded panel that rows sit in. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(Radius.l).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

/** The corners of row [i] of [n] in a list drawn as one panel. */
fun panelShape(i: Int, n: Int): RoundedCornerShape {
    val top = if (i == 0) 20.dp else 0.dp
    val bottom = if (i == n - 1) 20.dp else 0.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** The small grey title above a panel. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Muted,
        modifier = modifier.padding(start = Space.m, top = Space.l, bottom = Space.s).semantics { heading() })
}

/** A row that opens something: icon, title, an optional value, and a chevron. */
@Composable
fun NavRow(@DrawableRes icon: Int, title: String, onClick: () -> Unit, value: String? = null) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = Space.m, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BatIcon(icon, size = 22.dp, tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(Space.m))
        // Large text: the value goes under the title instead of squeezing it.
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.padding(end = Space.s))
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1,
                overflow = TextOverflow.Ellipsis, translate = false)
        }
        Spacer(Modifier.width(Space.s))
        BatIcon(R.drawable.ic_chevron_right, size = 18.dp, tint = Muted)
    }
}

/** A pop-up menu: a step lighter than the panels it opens over, so its edges show. */
@Composable
fun BatMenu(open: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(open, onDismiss, shape = Radius.m, content = content,
        containerColor = if (LocalPalette.current.isLight) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceVariant)
}

/** One line of a menu. [checked]: an option that is on or off, with a tick in the icon's place while on. */
@Composable
fun MenuItem(text: String, @DrawableRes icon: Int? = null, checked: Boolean? = null, danger: Boolean = false, onClick: () -> Unit) {
    val ink = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = { Text(text, color = ink) },
        leadingIcon = {
            if (icon != null) BatIcon(icon, tint = ink)
            else if (checked == true) BatIcon(R.drawable.ic_check, tint = MaterialTheme.colorScheme.primary)
            else Spacer(Modifier.size(20.dp))
        },
        onClick = onClick,
        modifier = if (checked != null) Modifier.semantics { selected = checked } else Modifier,
    )
}

/** A neutral button for anything that isn't the screen's main action. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = TapSize), shape = Radius.m,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
    ) { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
}

/** iOS-style segmented control: a grey track with the chosen option on a raised pill. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val p = LocalPalette.current
    val track = if (p.isLight) Color(0xFFE3E3E8) else if (p.black) Color(0xFF1C1C1E) else Color(0xFF2C2C2E)
    val thumb = if (p.isLight) Color.White else Color(0xFF5A5A5F)
    Row(Modifier.fillMaxWidth().clip(Radius.m).background(track).padding(2.dp).selectableGroup()) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).clip(Radius.s)
                    .background(if (i == selected) thumb else Color.Transparent)
                    .selectable(selected = i == selected, role = Role.Tab) { onSelect(i) }.heightIn(min = 44.dp).padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 1,
                    fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
