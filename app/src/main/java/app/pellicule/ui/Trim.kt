package app.pellicule.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.Media
import app.pellicule.data.VideoTrim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Couper une vidéo : une bande d'images de toute la vidéo, deux poignées pour le début et la fin, et en
 * grand l'image à l'endroit de la poignée qu'on déplace. Puis on enregistre une copie.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimScreen(vm: MainViewModel, m: Media) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val total = m.duration.coerceAtLeast(1L).toFloat()
    var range by remember { mutableStateOf(0f..total) }
    /** Moment montré en grand : la poignée déplacée en dernier. */
    var shownAt by remember { mutableFloatStateOf(0f) }
    var shownIsEnd by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var job by remember { mutableStateOf<Job?>(null) }
    var askLeave by remember { mutableStateOf(false) }

    // Lecture des images de la vidéo (une à la fois : MediaMetadataRetriever ne se partage pas entre fils)
    val retriever = remember { MediaMetadataRetriever() }
    val lock = remember { Mutex() }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(m.id) {
        withContext(Dispatchers.IO) { lock.withLock { runCatching { retriever.setDataSource(context, m.uri) }.onSuccess { ready = true } } }
    }
    DisposableEffect(Unit) {
        vm.immersive = true
        onDispose {
            vm.immersive = false
            // Libéré après la dernière image demandée (hors du fil d'affichage)
            vm.app.scope.launch(Dispatchers.IO) { lock.withLock { runCatching { retriever.release() } } }
        }
    }
    suspend fun frame(ms: Long, size: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!ready) null else runCatching {
                retriever.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
            }.getOrNull()
        }
    }
    // Image en grand : chargée juste après le dernier mouvement (pas à chaque pixel déplacé)
    val big by produceState<Bitmap?>(null, shownAt, ready) {
        if (!ready) return@produceState
        delay(60)
        frame(shownAt.toLong(), 1280)?.let { value = it }
    }
    val strip by produceState<List<Bitmap>>(emptyList(), ready) {
        if (!ready) return@produceState
        val n = 8
        val out = ArrayList<Bitmap>()
        for (i in 0 until n) frame((total * (i + 0.5f) / n).toLong(), 160)?.let { out += it; value = out.toList() }
    }

    val changed = range.start > 0f || range.endInclusive < total
    val tooShort = range.endInclusive - range.start < 1000f
    fun leave() { if (changed && progress < 0f) askLeave = true else vm.back() }
    androidx.activity.compose.BackHandler { if (job == null) leave() }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { leave() }) { Icon(Icons.Rounded.Close, "Fermer", tint = Color.White) }
            Text("Couper la vidéo", color = Color.White, fontSize = 18.sp, maxLines = 1, modifier = Modifier.weight(1f))
            Button(enabled = changed && !tooShort && job == null, modifier = Modifier.padding(end = 8.dp), onClick = {
                progress = 0f
                job = scope.launch {
                    runCatching { VideoTrim.trim(context, m, range.start.toLong(), range.endInclusive.toLong()) { progress = it } }
                        .onSuccess { vm.say("Copie coupée enregistrée dans « ${m.bucket} »"); vm.repo.scheduleReload(0); vm.back() }
                        .onFailure { e -> if (e !is kotlinx.coroutines.CancellationException) vm.say(e.message ?: "Découpe impossible") }
                    progress = -1f; job = null
                }
            }) { Text("Enregistrer une copie") }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val b = big
            if (b != null) Image(b.asImageBitmap(), "Image à ${formatDuration(shownAt.toLong())}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else CircularProgressIndicator(color = Color.White)
            Text((if (shownIsEnd) "Fin" else "Début") + " · " + formatDuration(shownAt.toLong()), color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(Color(0x99000000), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Column(Modifier.fillMaxWidth().background(Color(0xFF111111)).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${formatDuration(range.start.toLong())} – ${formatDuration(range.endInclusive.toLong())}", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.width(8.dp))
                Text(if (tooShort) "au moins 1 s" else "(${formatDuration((range.endInclusive - range.start).toLong())})",
                    color = if (tooShort) Color(0xFFFF8A80) else Color(0xFFAAAAAA), fontSize = 13.sp)
            }
            Spacer(Modifier.height(8.dp))
            // Bande d'images de toute la vidéo, sous les poignées
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 10.dp).clip(RoundedCornerShape(6.dp))) {
                    strip.forEach { f -> Image(f.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).height(44.dp)) }
                }
                RangeSlider(range, { r ->
                    if (r.start != range.start) { shownAt = r.start; shownIsEnd = false }
                    else if (r.endInclusive != range.endInclusive) { shownAt = r.endInclusive; shownIsEnd = true }
                    range = r
                }, valueRange = 0f..total,
                    // Barre transparente : on voit les images ; le passage gardé est éclairci, le reste assombri
                    colors = androidx.compose.material3.SliderDefaults.colors(
                        thumbColor = Color.White, activeTrackColor = Color(0x40FFFFFF), inactiveTrackColor = Color(0xB0000000),
                    ),
                    // Les poignées sont au bord de l'écran : sans ça, les tirer déclencherait le geste « Retour » d'Android
                    modifier = Modifier.fillMaxWidth().systemGestureExclusion())
            }
            Text("Tire les deux poignées pour garder seulement ce passage. L'original n'est pas modifié.", color = Color(0xFFAAAAAA), fontSize = 12.sp)
        }
    }
    if (progress >= 0f) AlertDialog(
        onDismissRequest = {},
        title = { Text("Découpe…") },
        text = { Column { LinearProgressIndicator({ progress }, Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)); Text("${(progress * 100).toInt()} %") } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { job?.cancel() }) { Text("Annuler") } },
    )
    if (askLeave) AlertDialog(
        onDismissRequest = { askLeave = false },
        title = { Text("Abandonner la découpe ?") },
        confirmButton = { TextButton(onClick = { askLeave = false; vm.back() }) { Text("Abandonner") } },
        dismissButton = { TextButton(onClick = { askLeave = false }) { Text("Continuer") } },
    )
}
