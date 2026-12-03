package app.pellicule.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.Media
import app.pellicule.data.Timeline
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Vignette : photo recadrée, durée pour les vidéos, cœur des favoris, coche en sélection. */
@Composable
fun Thumb(m: Media, selected: Boolean, selecting: Boolean, modifier: Modifier = Modifier, corner: Int = 0, square: Boolean = true) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    Box(modifier.let { if (square) it.aspectRatio(1f) else it }.clip(RoundedCornerShape(corner.dp)).background(c.surfaceContainerHigh)) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(m.uri).size(320).precision(Precision.INEXACT).crossfade(120)
                .memoryCacheKey("t${m.id}-${m.modified}").build(),
            contentDescription = m.name, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().padding(if (selected) 10.dp else 0.dp).clip(RoundedCornerShape(if (selected) 10.dp else 0.dp)),
        )
        if (m.isVideo) Row(Modifier.align(Alignment.TopEnd).padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatDuration(m.duration), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        if (m.favorite) Icon(Icons.Rounded.Favorite, "Favori", tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).size(14.dp))
        if (selected) Icon(Icons.Rounded.CheckCircle, "Sélectionné", tint = c.primary,
            modifier = Modifier.align(Alignment.TopStart).padding(4.dp).size(22.dp).background(c.surface, CircleShape))
        else if (selecting) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(18.dp).border(1.5.dp, Color.White, CircleShape))
    }
}

/**
 * Grille de photos par sections (jour ou mois) : pincer pour changer le nombre de colonnes,
 * appui long puis glisser pour sélectionner une série, ascenseur rapide avec la date.
 */
@Composable
fun MediaGrid(
    items: List<Media>,
    selection: Set<Long>,
    columns: Int,
    onColumns: ((Int) -> Unit)?,
    onOpen: (Media) -> Unit,
    onToggle: (Long) -> Unit,
    onSelect: (Collection<Long>, Boolean) -> Unit,
    state: LazyGridState,
    modifier: Modifier = Modifier,
    grouped: Boolean = true,
    bottomPadding: androidx.compose.ui.unit.Dp = 96.dp,
    header: (@Composable () -> Unit)? = null,
) {
    val byMonth = columns >= 6
    val sections = remember(items, byMonth, grouped) { if (grouped) Timeline.group(items, { it.date }, byMonth) else listOf(Timeline.Section("tout", "", items)) }
    // Position de chaque élément dans la liste « à plat » (pour sélectionner d'un glissé)
    val flatIndex = remember(sections) { HashMap<Long, Int>().apply { var i = 0; sections.forEach { s -> s.items.forEach { put(it.id, i++) } } } }
    val flat = remember(sections) { sections.flatMap { it.items } }
    val scope = rememberCoroutineScope()
    val selecting = selection.isNotEmpty()
    val currentSelection by androidx.compose.runtime.rememberUpdatedState(selection)
    val drag = remember { DragSelection() }
    val gap = if (columns >= 6) 1.dp else 2.dp

    Box(modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns), state = state,
            contentPadding = PaddingValues(bottom = bottomPadding),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(gap),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxSize()
                // Pincer à deux doigts : plus ou moins de colonnes
                .let { m ->
                    if (onColumns == null) m else m.pointerInput(columns) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var zoom = 1f
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.size >= 2) {
                                    zoom *= event.calculateZoom()
                                    if (zoom > 1.3f) { onColumns(columns - 1); zoom = 1f }
                                    else if (zoom < 0.77f) { onColumns(columns + 1); zoom = 1f }
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                }
                // Appui long (sur la vignette) puis glisser : sélection d'une série. La grille suit le doigt
                // avant le défilement (passe « Initial ») et le consomme pendant la sélection.
                .pointerInput(flat) {
                    fun indexAt(p: Offset): Int? = state.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                        val o = info.offset; val s = info.size
                        p.x >= o.x && p.x < o.x + s.width && p.y >= o.y && p.y < o.y + s.height
                    }?.let { info -> (info.key as? Long)?.let { flatIndex[it] } }
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        drag.lastRange = null
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: break
                            val anchor = drag.anchor
                            if (anchor >= 0 && event.changes.size == 1 && change.pressed) {
                                change.consume()
                                val h = size.height
                                if (change.position.y < 80) scope.launch { state.scrollBy(-30f) }
                                else if (change.position.y > h - 80) scope.launch { state.scrollBy(30f) }
                                val i = indexAt(change.position)
                                if (i != null) {
                                    val range = minOf(anchor, i)..maxOf(anchor, i)
                                    val prev = drag.lastRange ?: anchor..anchor
                                    if (range != prev) {
                                        // Ce qui sort de la plage reprend son état ; ce qui y entre suit le premier élément
                                        onSelect(prev.filter { it !in range }.map { flat[it].id }, !drag.adding)
                                        onSelect(range.map { flat[it].id }, drag.adding)
                                        drag.lastRange = range
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        drag.anchor = -1
                    }
                },
        ) {
            if (header != null) item(span = { GridItemSpan(maxLineSpan) }, key = "header") { header() }
            sections.forEach { s ->
                if (grouped) item(span = { GridItemSpan(maxLineSpan) }, key = "s-" + s.key) {
                    val all = s.items.all { it.id in selection }
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(s.title, fontSize = if (byMonth) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                        // Toute la journée d'un coup
                        if (selecting) Checkbox(all, { on -> onSelect(s.items.map { it.id }, on) }, Modifier.height(24.dp))
                    }
                }
                items(s.items, key = { it.id }) { m ->
                    Thumb(m, m.id in selection, selecting, Modifier.combinedClickable(
                        onClick = { if (selecting) onToggle(m.id) else onOpen(m) },
                        onLongClick = {
                            val i = flatIndex[m.id] ?: return@combinedClickable
                            drag.anchor = i
                            drag.adding = m.id !in currentSelection
                            drag.lastRange = null
                            onSelect(listOf(m.id), drag.adding)
                        },
                    ))
                }
            }
        }
        if (flat.size > 120) FastScroller(state, sections, Modifier.align(Alignment.CenterEnd))
    }
}

/** Ascenseur à droite : on le tire pour aller vite à une date (affichée à côté). */
@Composable
private fun FastScroller(state: LazyGridState, sections: List<Timeline.Section<Media>>, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(0f) }
    val scrolling by remember { derivedStateOf { state.isScrollInProgress } }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragging) { if (scrolling || dragging) visible = true else { delay(1500); visible = false } }
    val total by remember { derivedStateOf { state.layoutInfo.totalItemsCount.coerceAtLeast(1) } }
    val current by remember { derivedStateOf { if (dragging) fraction else state.firstVisibleItemIndex.toFloat() / total } }
    // Titre de la section à cet endroit
    val starts = remember(sections) {
        var i = 0
        sections.map { s -> val start = i; i += s.items.size + 1; start to s.title }
    }
    BoxWithConstraints(modifier.fillMaxHeight().width(64.dp)) {
        val h = constraints.maxHeight.toFloat()
        val thumbH = with(LocalDensity.current) { 48.dp.toPx() }
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().pointerInput(sections) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, _ ->
                        fraction = (change.position.y / h).coerceIn(0f, 1f)
                        scope.launch { state.scrollToItem((fraction * (total - 1)).roundToInt()) }
                    },
                )
            }) {
                val y = (current * (h - thumbH)).coerceIn(0f, h - thumbH)
                Box(Modifier.offset { IntOffset(0, y.roundToInt()) }.align(Alignment.TopEnd).padding(end = 4.dp)
                    .size(width = 8.dp, height = 48.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primary))
                if (dragging) {
                    val idx = (fraction * (total - 1)).roundToInt()
                    val label = starts.lastOrNull { it.first <= idx }?.second ?: ""
                    Text(label, color = MaterialTheme.colorScheme.onPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.offset { IntOffset(-(170.dp.roundToPx()), y.roundToInt() + 8) }.align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary).padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
        }
    }
}

/** Souvenirs « Il y a 1 an » : une carte par année. */
@Composable
fun Memories(memories: Map<Int, List<Media>>, onOpen: (List<Media>) -> Unit) {
    if (memories.isEmpty()) return
    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(top = 8.dp)) {
        memories.entries.sortedBy { it.key }.forEach { (years, list) ->
            item(key = "m$years") {
                Box(Modifier.width(130.dp).height(180.dp).clip(RoundedCornerShape(16.dp)).clickable { onOpen(list) }) {
                    Thumb(list.first(), false, false, Modifier.fillMaxSize(), square = false)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))))
                    Text(if (years == 1) "Il y a 1 an" else "Il y a $years ans", color = Color.White, fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp, modifier = Modifier.align(Alignment.BottomStart).padding(12.dp))
                }
            }
        }
    }
}

/** Sélection en glissant : l'élément de départ (appui long), le sens (ajouter ou retirer), la plage en cours. */
private class DragSelection {
    var anchor = -1
    var adding = true
    var lastRange: IntRange? = null
}
