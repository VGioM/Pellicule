package app.pellicule.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.MapClusters
import app.pellicule.data.Media
import app.pellicule.data.Mercator
import app.pellicule.data.WorldMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Tracés du fond de carte, en coordonnées du monde (0 à 1), préparés une fois. */
private class MapPaths(val land: Path, val lakes: Path, val borders: Path)

private fun paths(w: WorldMap): MapPaths {
    fun build(list: List<FloatArray>, close: Boolean) = Path().apply {
        for (r in list) {
            if (r.size < 4) continue
            moveTo(Mercator.x(r[0].toDouble()).toFloat(), Mercator.y(r[1].toDouble()).toFloat())
            var i = 2
            while (i < r.size) { lineTo(Mercator.x(r[i].toDouble()).toFloat(), Mercator.y(r[i + 1].toDouble()).toFloat()); i += 2 }
            if (close) close()
        }
    }
    return MapPaths(build(w.land, true), build(w.lakes, true), build(w.borders, false))
}

/** Carte des photos : le monde (inclus dans l'appli, sans Internet), les photos regroupées par endroit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val all by vm.repo.all.collectAsState()
    val map by produceState<MapPaths?>(null) {
        value = withContext(Dispatchers.Default) { runCatching { paths(vm.app.assets.open("world.dat").use { WorldMap.load(it) }) }.getOrNull() }
    }
    // Photos localisées, en coordonnées du monde
    val located by produceState<List<Triple<Media, Float, Float>>?>(null, all) {
        val byId = all.orEmpty().associateBy { it.id }
        value = withContext(Dispatchers.Default) {
            runCatching { vm.app.indexer.locations() }.getOrDefault(emptyMap()).mapNotNull { (id, ll) ->
                byId[id]?.let { m -> Triple(m, Mercator.x(ll.second).toFloat(), Mercator.y(ll.first).toFloat()) }
            }
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Vue : centre (0 à 1) et largeur du monde en pixels
    var cx by remember { mutableFloatStateOf(0.5f) }
    var cy by remember { mutableFloatStateOf(0.45f) }
    var world by remember { mutableFloatStateOf(0f) }
    val minWorld = size.width * 0.9f
    val maxWorld = size.width * 20000f
    // Première vue : toutes les photos localisées, avec de la marge
    val pts = located
    if (world == 0f && size.width > 0 && pts != null) {
        if (pts.isEmpty()) { world = size.width.toFloat(); cx = 0.5f; cy = 0.45f }
        else {
            val minX = pts.minOf { it.second }; val maxX = pts.maxOf { it.second }
            val minY = pts.minOf { it.third }; val maxY = pts.maxOf { it.third }
            cx = (minX + maxX) / 2; cy = (minY + maxY) / 2
            val span = maxOf(maxX - minX, (maxY - minY) * size.width / size.height.coerceAtLeast(1), 0.002f)
            world = (size.width * 0.7f / span).coerceIn(minWorld, maxWorld)
        }
    }
    fun clampView() {
        world = world.coerceIn(minWorld, maxWorld)
        val halfW = size.width / 2f / world; val halfH = size.height / 2f / world
        cx = if (halfW >= 0.5f) 0.5f else cx.coerceIn(halfW, 1f - halfW)
        cy = if (halfH >= 0.5f) 0.5f else cy.coerceIn(halfH, 1f - halfH)
    }
    fun zoomAt(p: Offset, factor: Float) {
        val wx = cx + (p.x - size.width / 2f) / world; val wy = cy + (p.y - size.height / 2f) / world
        world = (world * factor).coerceIn(minWorld, maxWorld)
        cx = wx - (p.x - size.width / 2f) / world; cy = wy - (p.y - size.height / 2f) / world
        clampView()
    }
    val density = LocalDensity.current
    val cellPx = with(density) { 76.dp.toPx() }
    val bubble = 56.dp
    val bubblePx = with(density) { bubble.toPx() }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } },
            title = {
                Column {
                    Text("Carte")
                    pts?.let { Text("${it.size} photo${if (it.size > 1) "s" else ""} localisée${if (it.size > 1) "s" else ""}", fontSize = 12.sp, color = c.onSurfaceVariant) }
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(0.dp)).onSizeChanged { size = it }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomAt(it, 2.5f) }) }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) zoomAt(centroid, zoom)
                    cx -= pan.x / world; cy -= pan.y / world
                    clampView()
                }
            }) {
            val ocean = if (c.surface.luminance() < 0.5f) Color(0xFF15233A) else Color(0xFFAFCBE3)
            val landColor = if (c.surface.luminance() < 0.5f) Color(0xFF2E3B2F) else Color(0xFFF1EEE4)
            val m = map
            Canvas(Modifier.fillMaxSize()) {
                drawRect(ocean)
                if (m != null && world > 0f) withTransform({
                    translate(size.width / 2f - cx * world, size.height / 2f - cy * world)
                    scale(world, world, pivot = Offset.Zero)
                }) {
                    drawPath(m.land, landColor)
                    drawPath(m.lakes, ocean)
                    drawPath(m.borders, Color(0x66888888), style = Stroke(width = 1.2f / world))
                }
            }
            if (m == null || pts == null) LinearProgressIndicator(Modifier.align(Alignment.TopCenter))
            else if (pts.isEmpty()) Column(Modifier.align(Alignment.Center).background(c.surface.copy(alpha = 0.9f), RoundedCornerShape(16.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Map, null, tint = c.primary)
                Text("Aucune photo localisée pour l'instant", fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
                Text("Les photos prises avec la position activée apparaissent ici une fois analysées.", fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            // Pastilles : les photos de chaque endroit, regroupées selon le zoom
            if (pts != null && world > 0f) {
                val byId = remember(pts) { pts.associateBy { it.first.id } }
                val screen = pts.mapNotNull { (media, x, y) ->
                    val sx = (x - cx) * world + size.width / 2f; val sy = (y - cy) * world + size.height / 2f
                    if (sx < -bubblePx || sy < -bubblePx || sx > size.width + bubblePx || sy > size.height + bubblePx) null else Triple(media.id, sx, sy)
                }
                MapClusters.cluster(screen, cellPx).take(80).forEach { cl ->
                    val items = cl.ids.mapNotNull { byId[it]?.first }.sortedByDescending { it.date }
                    Box(Modifier.offset { IntOffset((cl.x - bubblePx / 2).roundToInt(), (cl.y - bubblePx / 2).roundToInt()) }
                        .size(bubble).clip(RoundedCornerShape(14.dp)).border(2.dp, Color.White, RoundedCornerShape(14.dp))
                        .clickable { vm.push(Screen.MapPhotos(items.map { it.id })) }) {
                        Thumb(items.first(), false, false, Modifier.size(bubble))
                        if (items.size > 1) Text("${items.size}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).background(Color(0xCC000000), CircleShape).padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                }
            }
        }
    }
}

private fun Color.luminance(): Float = 0.299f * red + 0.587f * green + 0.114f * blue
