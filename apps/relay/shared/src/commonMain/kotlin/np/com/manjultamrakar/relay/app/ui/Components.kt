@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph

internal val margin = 20.dp
private val round = 24.dp
private val square = 4.dp
internal val cardShape = RoundedCornerShape(round)
internal val gap = 2.dp

@Composable
internal fun segment(touch: InteractionSource, row: Int, rows: Int, column: Int = 0, columns: Int = 1): Shape {
    val pressed by touch.collectIsPressedAsState()
    val inner by animateDpAsState(if (pressed) round else square, MaterialTheme.motionScheme.fastSpatialSpec())
    fun corner(outer: Boolean) = if (outer) round else inner.coerceAtLeast(0.dp)
    val top = row == 0
    val bottom = row == rows - 1
    val start = column == 0
    val end = column == columns - 1
    return RoundedCornerShape(corner(top && start), corner(top && end), corner(bottom && end), corner(bottom && start))
}


private val digits = Regex("\\d+")

internal fun steady(text: String) = buildAnnotatedString {
    append(text)
    for (found in digits.findAll(text)) addStyle(SpanStyle(fontFeatureSettings = "tnum"), found.range.first, found.range.last + 1)
}

private fun unbroken(text: String) = text.split(", ").joinToString(", ") { if (it.length <= 16) it.replace(' ', '\u00a0') else it }

@Composable
internal fun MainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun SoftButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    FilledTonalButton(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun QuietButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    TextButton(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun GlyphButton(icon: Icon, label: String, onClick: () -> Unit, tint: Color = LocalContentColor.current) =
    IconButton(onClick, IconButtonDefaults.shapes(), colors = IconButtonDefaults.iconButtonColors(contentColor = tint)) { Glyph(icon, label) }

@Composable
internal fun cookieShape(on: Boolean): Shape {
    val progress by animateFloatAsState(if (on) 1f else 0f, MaterialTheme.motionScheme.slowSpatialSpec())
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    return remember(progress) {
        GenericShape { s, _ ->
            addPath(morph.toPath(progress.coerceIn(0f, 1f)).apply { transform(Matrix().apply { scale(s.width, s.height) }) })
        }
    }
}

@Composable
internal fun Badge(icon: Icon, active: Boolean, modifier: Modifier = Modifier, side: Dp = 44.dp, tonal: Boolean = false, shape: Shape = cookieShape(active)) {
    val colors = MaterialTheme.colorScheme
    val behind by animateColorAsState(if (!active) colors.surfaceContainer else if (tonal) colors.primaryContainer else colors.primary, MaterialTheme.motionScheme.defaultEffectsSpec())
    val drawn by animateColorAsState(if (!active) colors.onSurfaceVariant else if (tonal) colors.onPrimaryContainer else colors.onPrimary, MaterialTheme.motionScheme.defaultEffectsSpec())
    Box(modifier.size(side).background(behind, shape), Alignment.Center) { Icon(icon.vector, null, Modifier.size(side * 0.5f), drawn) }
}

@Composable
internal fun <T> Choice(options: List<T>, chosen: T, label: (T) -> String, choose: (T) -> Unit, modifier: Modifier = Modifier) =
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelLarge
        val density = LocalDensity.current
        val widths = options.map { with(density) { measurer.measure(label(it), style, maxLines = 1, softWrap = false).size.width.toDp() } + 28.dp }
        if (widths.fold(ButtonGroupDefaults.ConnectedSpaceBetween * (options.size - 1)) { sum, w -> sum + w } <= maxWidth) Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            options.forEachIndexed { i, option ->
                ToggleButton(
                    option == chosen, { choose(option) }, Modifier.weight(widths[i].value).semantics { role = Role.RadioButton },
                    colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(label(option), maxLines = 1) }
            }
        } else Column(Modifier.selectableGroup()) {
            for (option in options) Row(
                Modifier.fillMaxWidth().selectable(option == chosen, role = Role.RadioButton) { choose(option) }.heightIn(min = 48.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                RadioButton(option == chosen, null)
                Text(label(option), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }

@Composable
internal fun Section(name: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) =
    Row(modifier.fillMaxWidth().padding(start = margin + 4.dp, end = 8.dp, top = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        actions()
    }

@Composable
internal fun Detail(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, lines: Int = Int.MAX_VALUE, align: TextAlign? = null) =
    Text(steady(unbroken(text)), modifier, color, style = MaterialTheme.typography.bodyMedium, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)

@Composable
internal fun FileName(name: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val width = constraints.maxWidth
    val shown = remember(name, style, width) {
        fun fits(text: String) = measurer.measure(text, style, maxLines = 1, softWrap = false).size.width <= width
        if (fits(name)) name else {
            val end = name.takeLast(minOf(12, name.length / 2))
            var few = 0
            var many = name.length - end.length
            while (few < many) {
                val middle = (few + many + 1) / 2
                if (fits(name.take(middle).trimEnd() + "\u2026" + end)) few = middle else many = middle - 1
            }
            name.take(few).trimEnd() + "\u2026" + end
        }
    }
    Text(shown, if (shown == name) Modifier else Modifier.semantics { contentDescription = name }, style = style, maxLines = 1, softWrap = false)
}

@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Column(modifier.fillMaxWidth().padding(horizontal = margin).clip(cardShape), Arrangement.spacedBy(gap)) { content() }

@Composable
internal fun Modifier.card() = background(MaterialTheme.colorScheme.surfaceBright, RoundedCornerShape(square))

@Composable
internal fun Tile(onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) =
    Row(
        Modifier.fillMaxWidth().card().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 60.dp).padding(margin, 12.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )

@Composable
internal fun Toggle(title: String, text: String?, on: Boolean, change: (Boolean) -> Unit) =
    Row(
        Modifier.fillMaxWidth().card().toggleable(on, role = Role.Switch, onValueChange = change).heightIn(min = 60.dp).padding(margin, 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 24.dp), Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (text != null) Detail(text, Modifier.widthIn(max = 520.dp))
        }
        Switch(on, null)
    }

internal fun <T> LazyListScope.rows(items: List<T>, key: ((T) -> Any)? = null, onClick: ((T) -> Unit)? = null, content: @Composable (T) -> Unit) =
    itemsIndexed(items, key?.let { k -> { _, item -> k(item) } }) { i, item ->
        val touch = remember { MutableInteractionSource() }
        Surface(
            Modifier.animateItem().fillMaxWidth().padding(start = margin, end = margin, bottom = if (i < items.lastIndex) gap else 0.dp),
            segment(touch, i, items.size), MaterialTheme.colorScheme.surfaceBright,
        ) {
            Box(
                Modifier.then(if (onClick != null) Modifier.clickable(touch, ripple()) { onClick(item) } else Modifier).heightIn(min = 68.dp).padding(start = margin, end = 12.dp, top = 12.dp, bottom = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) { content(item) }
        }
    }
