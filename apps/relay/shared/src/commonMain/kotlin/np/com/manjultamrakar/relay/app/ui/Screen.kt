package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import np.com.manjultamrakar.relay.app.AppModel

private val barHeight = 64.dp
private val titleHeight = 48.dp
private val rootRange = 40.dp
private val buttonSize = 48.dp
private val edge = 12.dp
private const val SMALL_TITLE = 0.78f

internal class Search(open: Boolean = false, text: String = "") {
    var open by mutableStateOf(open)
    val field = TextFieldState(text)
    val query get() = if (open) field.text.trim().toString() else ""

    fun close() {
        open = false
        field.clearText()
    }
}

@Composable
internal fun rememberSearch(): Search =
    rememberSaveable(saver = listSaver({ listOf(it.open, it.field.text.toString()) }, { Search(it[0] as Boolean, it[1] as String) })) { Search() }

internal class BarAction(
    val icon: Icon,
    val label: String,
    val lit: Boolean = false,
    val around: @Composable () -> Unit = {},
    val menu: @Composable () -> Unit = {},
    val run: () -> Unit,
)

internal class MenuEntry(val icon: Icon, val label: String, val danger: Boolean = false, val run: () -> Unit)

internal fun LazyListState.scrolled(): Float = if (firstVisibleItemIndex > 0) Float.MAX_VALUE else firstVisibleItemScrollOffset.toFloat()

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Screen(
    title: String,
    shell: Shell,
    scrolled: () -> Float,
    modifier: Modifier = Modifier,
    close: (() -> Unit)? = null,
    search: Search? = null,
    searchHint: String = "",
    actions: List<BarAction> = emptyList(),
    content: @Composable (PaddingValues) -> Unit,
) {
    val searching by animateFloatAsState(if (search?.open == true) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec())
    val opened = searching.coerceIn(0f, 1f)
    val top = if (close != null) shell.titleBar else 0.dp
    val below = if (close != null) titleHeight else 0.dp
    val behind = MaterialTheme.colorScheme.surfaceContainer
    if (search != null) shell.back(search.open, search::close)
    Box(modifier.fillMaxSize(), Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            content(PaddingValues(top = top + barHeight + below * (1f - opened), bottom = 96.dp))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp).background(Brush.verticalGradient(listOf(behind.copy(alpha = 0f), behind))))
            TitleBar(title, scrolled, top, below, close, search, searchHint, opened, actions)
        }
    }
}

@Composable
private fun TitleBar(
    title: String, scrolled: () -> Float, top: Dp, below: Dp, close: (() -> Unit)?,
    search: Search?, searchHint: String, opened: Float, actions: List<BarAction>,
) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val behind = MaterialTheme.colorScheme.surfaceContainer
    val range = with(LocalDensity.current) { (if (below > 0.dp) below else rootRange).toPx() }
    val moved = (scrolled() / range).coerceIn(0f, 1f)
    val small = maxOf(moved, opened)
    val height = top + barHeight + below * (1f - small)
    val start = if (close != null) edge + buttonSize + edge else margin + 4.dp
    val taken = edge + buttonSize * actions.size + gap * (actions.size - 1).coerceAtLeast(0) + 8.dp
    val beside = maxWidth - start - taken
    val titleWidth = if (close != null) minOf(beside / SMALL_TITLE, maxWidth - (margin + 4.dp) * 2) else beside
    Box(Modifier.fillMaxWidth().height(height).background(behind).pointerInput(Unit) {})
    Box(
        Modifier.offset(y = height).fillMaxWidth().height(16.dp).graphicsLayer { alpha = moved }
            .background(Brush.verticalGradient(listOf(behind, behind.copy(alpha = 0f)))),
    )
    Box(Modifier.padding(top = top).fillMaxWidth().height(barHeight)) {
        Text(
            title,
            Modifier.align(Alignment.CenterStart).offset(lerp(margin + 4.dp, start, small), (barHeight + below) / 2 * (if (below > 0.dp) 1f - small else 0f))
                .widthIn(max = titleWidth).graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    scaleX = lerp(1f, SMALL_TITLE, small)
                    scaleY = scaleX
                    alpha = 1f - opened
                }.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (close != null) BackButton(Modifier.align(Alignment.CenterStart).padding(start = edge)) { if (search?.open == true) search.close() else close() }
        AnimatedVisibility(search?.open != true, Modifier.align(Alignment.CenterEnd).padding(end = edge), fadeIn(), fadeOut()) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) { actions.forEachIndexed { i, a -> ActionButton(a, i, actions.size) } }
        }
        if (search != null && (search.open || opened > 0f)) {
            val full = this@BoxWithConstraints.maxWidth - edge - (if (close != null) start else edge)
            SearchField(search, searchHint, Modifier.align(Alignment.CenterEnd).padding(end = edge).width(lerp(buttonSize, full, opened)))
        }
    }
}

@Composable
internal fun CompactBar(title: String, shell: Shell, close: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = shell.titleBar).height(barHeight).padding(horizontal = edge), Arrangement.spacedBy(edge), Alignment.CenterVertically) {
        BackButton(onClick = close)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun BackButton(modifier: Modifier = Modifier, onClick: () -> Unit) = Box(modifier) { ActionButton(BarAction(Icon.Back, "Back", run = onClick), 0, 1) }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ActionButton(a: BarAction, at: Int, count: Int) {
    val touch = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val behind by animateColorAsState(if (a.lit) colors.surfaceContainerHighest else colors.surfaceBright, MaterialTheme.motionScheme.fastEffectsSpec())
    Box {
        TooltipBox(TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below), { PlainTooltip { Text(a.label) } }, rememberTooltipState()) {
            Surface(a.run, Modifier.size(buttonSize).semantics { role = Role.Button }, shape = segment(touch, 0, 1, at, count), color = behind, interactionSource = touch) {
                Box(contentAlignment = Alignment.Center) {
                    Glyph(a.icon, a.label, Modifier.size(22.dp))
                    a.around()
                }
            }
        }
        a.menu()
    }
}

@Composable
private fun SearchField(search: Search, hint: String, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(search.open) { if (search.open) focus.requestFocus() }
    Surface(modifier.height(buttonSize), CircleShape, colors.surfaceBright) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icon.Search, null, Modifier.padding(horizontal = 13.dp).size(22.dp))
            Box(Modifier.weight(1f), Alignment.CenterStart) {
                if (search.field.text.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1, softWrap = false)
                BasicTextField(
                    search.field, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = hint }, lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                )
            }
            GlyphButton(Icon.Close, "Stop searching", search::close, colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Menu(open: Boolean, close: () -> Unit, vararg groups: List<MenuEntry>) {
    val colors = MaterialTheme.colorScheme
    DropdownMenu(open, close, containerColor = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
        groups.filter { it.isNotEmpty() }.forEachIndexed { i, group ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            for (e in group) DropdownMenuItem(
                { Text(e.label) }, { close(); e.run() }, leadingIcon = { Glyph(e.icon) },
                colors = if (e.danger) MenuDefaults.itemColors(textColor = colors.error, leadingIconColor = colors.error) else MenuDefaults.itemColors(),
            )
        }
    }
}

@Composable
internal fun clearAction(clear: () -> Unit): BarAction {
    var open by remember { mutableStateOf(false) }
    return BarAction(Icon.More, "More", open, menu = { Menu(open, { open = false }, listOf(MenuEntry(Icon.Trash, "Clear list", danger = true, run = clear))) }) { open = true }
}

internal fun searchAction(search: Search) = BarAction(Icon.Search, "Search") { search.open = true }

internal fun historyAction(model: AppModel, open: () -> Unit) = BarAction(Icon.History, "History", around = { TransferRing(model) }, run = open)

@Composable
private fun TransferRing(model: AppModel) {
    val transfers by model.transfers.collectAsState()
    val running = unfinishedOf(transfers)
    if (running.isEmpty()) return
    var done = 0L
    var total = 0L
    for (p in transfers) if (p.id in running) key(p.id) {
        val s by p.status.collectAsState()
        done += s.bytesDone
        total += s.bytesTotal
    }
    val fraction = if (total > 0) done.toFloat() / total else 0f
    CircularProgressIndicator({ fraction }, Modifier.size(40.dp).clearAndSetSemantics {}, strokeWidth = 2.5.dp, trackColor = Color.Transparent)
}
