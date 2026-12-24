package com.mdlink.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LocalPalette = staticCompositionLocalOf { DarkPalette }
val C @Composable get() = LocalPalette.current

@Composable
fun AppTheme(theme: String, content: @Composable () -> Unit) {
    val dark = theme == "dark" || (theme == "system" && androidx.compose.foundation.isSystemInDarkTheme())
    val p = if (dark) DarkPalette else LightPalette
    val base = if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        base.copy(
            primary = p.primary, onPrimary = p.onPrimary, background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text,
            onSurfaceVariant = p.muted, surfaceContainer = p.surface, surfaceContainerHigh = p.card, surfaceContainerHighest = p.raised,
            outline = p.line, outlineVariant = p.line, error = p.danger, secondaryContainer = p.raised, onSecondaryContainer = p.text,
        ),
        typography = Letters,
    ) { CompositionLocalProvider(LocalPalette provides p, LocalContentColor provides p.text, content = content) }
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val Onest = androidx.compose.ui.text.font.FontFamily(listOf(400, 500, 600).map {
    androidx.compose.ui.text.font.Font(com.mdlink.app.R.font.onest, FontWeight(it), variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(it)))
})

object Type {
    private val base = TextStyle(fontFamily = Onest, fontFeatureSettings = "tnum")
    val figure = base.copy(fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp)
    val title = base.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp)
    val hero = base.copy(fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
    val section = base.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val item = base.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
    val body = base.copy(fontSize = 15.sp, lineHeight = 21.sp)
    val small = base.copy(fontSize = 13.5.sp, lineHeight = 18.sp)
}

private val Letters = androidx.compose.material3.Typography().run {
    copy(
        bodyLarge = bodyLarge.copy(fontFamily = Onest), bodyMedium = bodyMedium.copy(fontFamily = Onest), bodySmall = bodySmall.copy(fontFamily = Onest),
        labelLarge = labelLarge.copy(fontFamily = Onest), labelMedium = labelMedium.copy(fontFamily = Onest), labelSmall = labelSmall.copy(fontFamily = Onest),
        headlineSmall = headlineSmall.copy(fontFamily = Onest, fontWeight = FontWeight.SemiBold), titleMedium = titleMedium.copy(fontFamily = Onest),
    )
}

@Composable
fun Title(text: String, modifier: Modifier = Modifier) = Text(text, modifier.semantics { heading() }, style = Type.title)

@Composable
fun Section(text: String, action: String? = null, onAction: () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f).semantics { heading() }, style = Type.section)
    if (action != null) TextButton(onAction) { Text(action, color = C.link) }
}

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, pad: Int = 18, fill: Float = 0f, fillColor: Color = Color.Transparent, content: @Composable ColumnScope.() -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val shown by animateFloatAsState(fill, label = "fill")
    val m = modifier.fillMaxWidth().press(touch).clip(RoundedCornerShape(CardRadius)).background(C.surface)
        .drawBehind { if (fill > 0f) drawRect(fillColor, size = size.copy(width = size.width * shown)) }
    Column((if (onClick != null) m.clickable(touch, LocalIndication.current, role = Role.Button, onClick = onClick) else m).padding(pad.dp).animateContentSize(), content = content)
}

@Composable
fun Glyph(icon: ImageVector, tint: Color = C.text, size: Int = 22, label: String? = null) = Icon(icon, label, Modifier.size(size.dp), tint)

@Composable
fun Badge(icon: ImageVector, tint: Color, size: Int = 44) =
    Box(Modifier.size(size.dp).clip(CircleShape).background(tint.copy(alpha = .18f)), Alignment.Center) { Glyph(icon, tint, size / 2) }

/** Things give a little under the finger. */
@Composable
fun Modifier.press(source: androidx.compose.foundation.interaction.InteractionSource): Modifier {
    val down by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) .96f else 1f, androidx.compose.animation.core.spring(.55f, 700f), label = "press")
    return graphicsLayer { scaleX = s; scaleY = s }
}

/** State is told by icon and words; colour only supports it. */
@Composable
fun Status(text: String, color: Color, icon: ImageVector? = null) = Row(verticalAlignment = Alignment.CenterVertically) {
    if (icon != null) Glyph(icon, color, 15) else Box(Modifier.size(8.dp).background(color, CircleShape))
    Spacer(Modifier.width(6.dp))
    Text(text, color = color, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun MainButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, touch: MutableInteractionSource = remember { MutableInteractionSource() }, onClick: () -> Unit) = Button(
    onClick, modifier.press(touch).heightIn(min = 54.dp), enabled, RoundedCornerShape(ControlRadius), interactionSource = touch,
    colors = ButtonDefaults.buttonColors(disabledContainerColor = C.raised, disabledContentColor = C.muted),
) {
    if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
    Text(text, style = Type.item.copy(fontWeight = FontWeight.SemiBold))
}

@Composable
fun QuietButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, tint: Color = C.text, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(ControlRadius),
    colors = ButtonDefaults.buttonColors(containerColor = if (tint == C.danger) tint.copy(alpha = .14f) else C.raised, contentColor = tint), contentPadding = PaddingValues(horizontal = 16.dp),
) {
    if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
    Text(text, style = Type.item, maxLines = 1)
}

@Composable
fun IconAction(icon: ImageVector, label: String, tint: Color = C.muted, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(48.dp)) { Glyph(icon, tint, label = label) }

@Composable
fun Empty(icon: ImageVector, title: String, text: String, action: String? = null, onAction: () -> Unit = {}) = Column(
    Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
) {
    Box(Modifier.size(72.dp).clip(RoundedCornerShape(24.dp)).background(C.raised), Alignment.Center) { Glyph(icon, C.link, 30) }
    Spacer(Modifier.height(4.dp))
    Text(title, style = Type.section, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Text(text, color = C.muted, style = Type.body, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    if (action != null) { Spacer(Modifier.height(4.dp)); MainButton(action, onClick = onAction) }
}

/** Explains a permission before Android's own dialog appears. */
@Composable
fun PermissionCard(icon: ImageVector, title: String, why: String, allow: String = "Allow", onAllow: () -> Unit) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) { Badge(icon, C.link, 40); Spacer(Modifier.width(12.dp)); Text(title, style = Type.section) }
    Spacer(Modifier.height(10.dp))
    Text(why, color = C.muted, style = Type.body)
    Spacer(Modifier.height(14.dp))
    MainButton(allow, onClick = onAllow)
}

@Composable
fun Toggle(title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, style = Type.item); Text(text, color = C.muted, style = Type.small) }
    Spacer(Modifier.width(12.dp))
    Switch(on, null)
}

@Composable
fun Choice(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(ControlRadius)).background(C.raised).padding(4.dp),
) {
    for ((k, label) in options) Box(
        Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape((ControlRadius.value - 3).dp)).background(if (k == selected) C.text else Color.Transparent)
            .clickable(role = Role.Tab) { onSelect(k) },
        Alignment.Center,
    ) { Text(label, color = if (k == selected) C.bg else C.muted, style = Type.item) }
}

/** What went wrong already has words; this adds what to do next. */
fun advice(code: String): String = when (code) {
    "UNREACHABLE", "TIMEOUT" -> "Check that both devices are on the same Wi-Fi, or connect a USB cable."
    "CONNECTION_LOST" -> "It continues by itself when the devices reconnect."
    "INSUFFICIENT_STORAGE" -> "Free some space, then send again."
    "AUTH_FAILED" -> "Remove the pairing on both devices and pair again."
    "NOT_TRUSTED", "REVOKED" -> "Pair the devices again."
    "PAIRING_FAILED" -> "Show a new code and try again."
    "VERSION" -> "Update the app on both devices."
    "CHECKSUM" -> "The damaged file is sent again automatically."
    "NOT_FOUND" -> "Select the file again."
    else -> ""
}
