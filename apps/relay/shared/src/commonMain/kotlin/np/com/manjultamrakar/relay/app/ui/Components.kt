@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph

internal val margin = 24.dp
private val corner = 24.dp
private val gap = 2.dp

@Composable
internal fun MorphButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun MorphTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    FilledTonalButton(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun MorphTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    TextButton(onClick, ButtonDefaults.shapes(), modifier, enabled, content = content)

@Composable
internal fun MorphIconButton(icon: Icon, label: String, onClick: () -> Unit, tint: Color = LocalContentColor.current) =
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
internal fun <T> Choice(options: List<T>, chosen: T, label: (T) -> String, choose: (T) -> Unit, modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues()) =
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(contentPadding),
        Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, option ->
            ToggleButton(
                checked = option == chosen,
                onCheckedChange = { choose(option) },
                modifier = Modifier.semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) { Text(label(option), maxLines = 1) }
        }
    }

@Composable
internal fun Section(name: String) =
    Text(name, Modifier.padding(margin, 20.dp, margin, 10.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun Detail(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier, color, style = MaterialTheme.typography.bodyMedium)

@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Column(modifier.padding(horizontal = margin).fillMaxWidth().clip(RoundedCornerShape(corner)), Arrangement.spacedBy(gap)) { content() }

@Composable
internal fun Tile(onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) =
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(20.dp, 16.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )

@Composable
internal fun Toggle(title: String, text: String?, on: Boolean, change: (Boolean) -> Unit) =
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .toggleable(on, role = Role.Switch, onValueChange = change).padding(20.dp, 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }

internal fun <T> LazyListScope.segments(items: List<T>, key: ((T) -> Any)? = null, onClick: ((T) -> Unit)? = null, content: @Composable (T) -> Unit) =
    itemsIndexed(items, key?.let { k -> { _, item -> k(item) } }) { i, item ->
        val top = if (i == 0) corner else 0.dp
        val bottom = if (i == items.lastIndex) corner else 0.dp
        Surface(
            Modifier.fillMaxWidth().padding(start = margin, end = margin, bottom = if (i == items.lastIndex) 0.dp else gap),
            RoundedCornerShape(top, top, bottom, bottom), MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(Modifier.then(if (onClick != null) Modifier.clickable { onClick(item) } else Modifier).padding(20.dp, 14.dp)) { content(item) }
        }
    }
