package app.pellicule.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.Media
import app.pellicule.data.MediaOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import android.graphics.ColorMatrix as AColorMatrix
import android.graphics.ColorMatrixColorFilter as AColorFilter

/** Réglages de couleur d'une retouche. */
data class Adjust(val brightness: Float = 0f, val contrast: Float = 0f, val saturation: Float = 0f, val warmth: Float = 0f, val filter: Int = 0)

private val FILTERS = listOf("Aucun", "Vif", "Doux", "Chaud", "Froid", "N&B", "Sépia", "Rétro")

/** Matrice de couleurs (Android) : réglages puis filtre. */
fun colorMatrix(a: Adjust): AColorMatrix {
    val m = AColorMatrix()
    // Filtres prédéfinis
    when (a.filter) {
        1 -> { m.postConcat(sat(1.35f)); m.postConcat(contrast(0.12f)) }
        2 -> { m.postConcat(sat(0.8f)); m.postConcat(contrast(-0.12f)); m.postConcat(bright(0.04f)) }
        3 -> m.postConcat(warm(0.6f))
        4 -> m.postConcat(warm(-0.6f))
        5 -> { m.postConcat(sat(0f)); m.postConcat(contrast(0.1f)) }
        6 -> m.postConcat(AColorMatrix(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        7 -> { m.postConcat(sat(0.7f)); m.postConcat(warm(0.35f)); m.postConcat(contrast(-0.15f)); m.postConcat(bright(0.05f)) }
    }
    m.postConcat(bright(a.brightness * 0.35f))
    m.postConcat(contrast(a.contrast * 0.6f))
    m.postConcat(sat(1f + a.saturation))
    m.postConcat(warm(a.warmth))
    return m
}

private fun sat(s: Float) = AColorMatrix().apply { setSaturation(s) }
private fun bright(b: Float) = AColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, b * 255, 0f, 1f, 0f, 0f, b * 255, 0f, 0f, 1f, 0f, b * 255, 0f, 0f, 0f, 1f, 0f))
private fun contrast(c: Float): AColorMatrix { val k = 1f + c; val t = (1f - k) * 128f; return AColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f)) }
private fun warm(w: Float) = AColorMatrix(floatArrayOf(1f + 0.12f * w, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f - 0.12f * w, 0f, 0f, 0f, 0f, 0f, 1f, 0f))

/** Applique rotation (degrés), symétrie, recadrage (0..1 sur l'image tournée) et couleurs. */
/** Quart de tour, miroir (horizontal, tel qu'affiché), puis petit angle (photo agrandie pour ne pas laisser de coin vide). */
fun turn(src: Bitmap, rotation: Int, flip: Boolean, angle: Float): Bitmap {
    val m = Matrix().apply { postRotate(rotation.toFloat()); if (flip) postScale(-1f, 1f) }
    val base = if (rotation == 0 && !flip) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    if (angle == 0f) return base
    val w = base.width; val h = base.height
    val s = app.pellicule.data.straightenScale(w, h, angle)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(out).drawBitmap(base, Matrix().apply {
        postTranslate(-w / 2f, -h / 2f); postRotate(angle); postScale(s, s); postTranslate(w / 2f, h / 2f)
    }, Paint(Paint.FILTER_BITMAP_FLAG))
    if (base !== src) base.recycle()
    return out
}

fun render(src: Bitmap, rotation: Int, flip: Boolean, angle: Float, crop: Rect, a: Adjust): Bitmap {
    val turned = turn(src, rotation, flip, angle)
    val x = (crop.left * turned.width).roundToInt().coerceIn(0, turned.width - 1)
    val y = (crop.top * turned.height).roundToInt().coerceIn(0, turned.height - 1)
    val w = (crop.width * turned.width).roundToInt().coerceIn(1, turned.width - x)
    val h = (crop.height * turned.height).roundToInt().coerceIn(1, turned.height - y)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(out).drawBitmap(turned, android.graphics.Rect(x, y, x + w, y + h), android.graphics.Rect(0, 0, w, h),
        Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = AColorFilter(colorMatrix(a)) })
    if (turned !== src) turned.recycle()
    return out
}

@Composable
fun EditorScreen(vm: MainViewModel, media: Media) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var rotation by remember { mutableIntStateOf(0) }
    var flip by remember { mutableStateOf(false) }
    var angle by remember { mutableFloatStateOf(0f) }
    var crop by remember { mutableStateOf(Rect(0f, 0f, 1f, 1f)) }
    var ratio by remember { mutableFloatStateOf(0f) } // 0 = libre
    var adjust by remember { mutableStateOf(Adjust()) }
    var saving by remember { mutableStateOf(false) }
    var askLeave by remember { mutableStateOf(false) }
    val changed = rotation != 0 || flip || angle != 0f || crop != Rect(0f, 0f, 1f, 1f) || adjust != Adjust()

    DisposableEffect(Unit) { vm.immersive = true; onDispose { vm.immersive = false } }
    BackHandler { if (changed) askLeave = true else vm.back() }
    LaunchedEffect(media.id) {
        preview = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, media.uri)) { d, info, _ ->
                    val s = 1600f / maxOf(info.size.width, info.size.height)
                    if (s < 1f) d.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.onFailure { error = "Cette photo ne peut pas être modifiée" }.getOrNull()
        }
    }
    // Aperçu tourné (le recadrage et les couleurs s'appliquent en direct par-dessus)
    val turned = remember(preview, rotation, flip, angle) { preview?.let { p -> turn(p, rotation, flip, angle) } }

    fun applyRatio(r: Float) {
        ratio = r
        val t = turned ?: return
        if (r == 0f) { crop = Rect(0f, 0f, 1f, 1f); return }
        // Le plus grand cadre centré de ce rapport
        val imgRatio = t.width.toFloat() / t.height
        crop = if (r > imgRatio) { val h = imgRatio / r; Rect(0f, (1 - h) / 2, 1f, (1 + h) / 2) }
        else { val w = r / imgRatio; Rect((1 - w) / 2, 0f, (1 + w) / 2, 1f) }
    }

    fun save() {
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    // Rendu final en pleine définition (au plus 4096 px de côté)
                    val full = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, media.uri)) { d, info, _ ->
                        val s = 4096f / maxOf(info.size.width, info.size.height)
                        if (s < 1f) d.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    val out = render(full, rotation, flip, angle, crop, adjust)
                    full.recycle()
                    MediaOps.saveEdited(context, media, out).also { out.recycle() }
                }
            }
            saving = false
            result.onSuccess { vm.say("Copie modifiée enregistrée dans « ${media.bucket} »"); vm.repo.scheduleReload(0); vm.back() }
                .onFailure { vm.say(it.message ?: "Enregistrement impossible") }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (changed) askLeave = true else vm.back() }) { Icon(Icons.Rounded.Close, "Fermer", tint = Color.White) }
            Text("Modifier", color = Color.White, fontSize = 18.sp, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
            if (changed) IconButton(onClick = { rotation = 0; flip = false; angle = 0f; crop = Rect(0f, 0f, 1f, 1f); ratio = 0f; adjust = Adjust() }) {
                Icon(Icons.AutoMirrored.Rounded.Undo, "Réinitialiser", tint = Color.White)
            }
            Button(onClick = { save() }, enabled = changed && !saving, modifier = Modifier.padding(end = 8.dp)) { Text("Enregistrer une copie") }
        }
        @Composable fun picture(m: Modifier) = Box(m.padding(16.dp), contentAlignment = Alignment.Center) {
            val t = turned
            when {
                error != null -> Text(error!!, color = Color.White)
                t == null -> CircularProgressIndicator(color = Color.White)
                else -> CropArea(t, adjust, crop, ratio, editable = tab == 0) { crop = it }
            }
            if (saving) CircularProgressIndicator()
        }
        // Outils
        @Composable fun toolbox(m: Modifier) = Column(m.background(Color(0xFF111111)).navigationBarsPadding().padding(bottom = 8.dp)) {
            when (tab) {
                0 -> Column {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Redresser", color = Color.White, fontSize = 13.sp, modifier = Modifier.width(86.dp))
                    Slider(angle, { angle = (it * 2).roundToInt() / 2f }, valueRange = -45f..45f, modifier = Modifier.weight(1f))
                    Text(if (angle == 0f) "0°" else String.format(java.util.Locale.FRANCE, "%+.1f°", angle), color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.width(52.dp).clickable { angle = 0f })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { rotation = (rotation + 90) % 360; crop = Rect(0f, 0f, 1f, 1f); if (ratio != 0f) ratio = 0f }) { Icon(Icons.Rounded.RotateRight, "Pivoter", tint = Color.White) }
                    IconButton(onClick = { flip = !flip; crop = Rect(1f - crop.right, crop.top, 1f - crop.left, crop.bottom) }) { Icon(Icons.Rounded.Flip, "Retourner", tint = Color.White) }
                    listOf(0f to "Libre", 1f to "1:1", 4f / 3 to "4:3", 3f / 4 to "3:4", 3f / 2 to "3:2", 16f / 9 to "16:9", 9f / 16 to "9:16").forEach { (r, l) ->
                        FilterChip(ratio == r, { applyRatio(r) }, { Text(l, color = Color.White) })
                    }
                }
                }
                1 -> Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    @Composable fun slider(label: String, v: Float, set: (Float) -> Unit) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.width(96.dp))
                            Slider(v, set, valueRange = -1f..1f, modifier = Modifier.weight(1f))
                            Text("${(v * 100).roundToInt()}", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(36.dp))
                        }
                    }
                    slider("Luminosité", adjust.brightness) { adjust = adjust.copy(brightness = it) }
                    slider("Contraste", adjust.contrast) { adjust = adjust.copy(contrast = it) }
                    slider("Saturation", adjust.saturation) { adjust = adjust.copy(saturation = it) }
                    slider("Chaleur", adjust.warmth) { adjust = adjust.copy(warmth = it) }
                }
                else -> Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val small = remember(preview) { preview?.let { Bitmap.createScaledBitmap(it, 160, (160f * it.height / it.width).roundToInt().coerceAtLeast(1), true) } }
                    FILTERS.forEachIndexed { i, name ->
                        Column(Modifier.clickable { adjust = adjust.copy(filter = i) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            small?.let {
                                Image(it.asImageBitmap(), name, contentScale = ContentScale.Crop,
                                    colorFilter = ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(colorMatrix(Adjust(filter = i)).array)),
                                    modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp))
                                        .let { m -> if (adjust.filter == i) m.background(Color.White) else m })
                            }
                            Text(name, color = if (adjust.filter == i) Color.White else Color(0xFFAAAAAA), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("Recadrer", "Réglages", "Filtres").forEachIndexed { i, l ->
                    TextButton(onClick = { tab = i }) { Text(l, color = if (tab == i) Color.White else Color(0xFF888888), fontSize = 15.sp) }
                }
            }
        }
        // Paysage : la photo à gauche, les outils dans une colonne à droite (sinon la photo n'a plus de place)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
                picture(Modifier.weight(1f).fillMaxHeight())
                toolbox(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
            } else Column(Modifier.fillMaxSize()) {
                picture(Modifier.weight(1f).fillMaxWidth())
                toolbox(Modifier.fillMaxWidth())
            }
        }
    }
    if (askLeave) AlertDialog(
        onDismissRequest = { askLeave = false },
        title = { Text("Abandonner les modifications ?") },
        confirmButton = { TextButton(onClick = { askLeave = false; vm.back() }) { Text("Abandonner") } },
        dismissButton = { TextButton(onClick = { askLeave = false }) { Text("Continuer") } },
    )
}

/** Image avec le cadre de recadrage : on tire les coins, ou le cadre entier. */
@Composable
private fun CropArea(bmp: Bitmap, adjust: Adjust, crop: Rect, ratio: Float, editable: Boolean, onCrop: (Rect) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val boxW = constraints.maxWidth.toFloat(); val boxH = constraints.maxHeight.toFloat()
        val s = minOf(boxW / bmp.width, boxH / bmp.height)
        val w = bmp.width * s; val h = bmp.height * s
        val left = (boxW - w) / 2; val top = (boxH - h) / 2
        val image = remember(bmp) { bmp.asImageBitmap() }
        Image(image, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
            colorFilter = ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(colorMatrix(adjust).array)))
        val current = rememberUpdatedRect(crop)
        Canvas(Modifier.fillMaxSize().pointerInput(editable, ratio, bmp) {
            if (!editable) return@pointerInput
            var mode = -1 // 0..3 coins, 4 déplacement
            detectDragGestures(
                onDragStart = { p ->
                    val r = current.value
                    val corners = listOf(Offset(left + r.left * w, top + r.top * h), Offset(left + r.right * w, top + r.top * h),
                        Offset(left + r.left * w, top + r.bottom * h), Offset(left + r.right * w, top + r.bottom * h))
                    mode = corners.indexOfFirst { (it - p).getDistance() < 70f }.takeIf { it >= 0 }
                        ?: if (p.x in (left + r.left * w)..(left + r.right * w) && p.y in (top + r.top * h)..(top + r.bottom * h)) 4 else -1
                },
                onDrag = { change, d ->
                    change.consume()
                    val r = current.value
                    val dx = d.x / w; val dy = d.y / h
                    val min = 0.08f
                    var n = when (mode) {
                        0 -> Rect((r.left + dx).coerceIn(0f, r.right - min), (r.top + dy).coerceIn(0f, r.bottom - min), r.right, r.bottom)
                        1 -> Rect(r.left, (r.top + dy).coerceIn(0f, r.bottom - min), (r.right + dx).coerceIn(r.left + min, 1f), r.bottom)
                        2 -> Rect((r.left + dx).coerceIn(0f, r.right - min), r.top, r.right, (r.bottom + dy).coerceIn(r.top + min, 1f))
                        3 -> Rect(r.left, r.top, (r.right + dx).coerceIn(r.left + min, 1f), (r.bottom + dy).coerceIn(r.top + min, 1f))
                        4 -> {
                            val mx = dx.coerceIn(-r.left, 1f - r.right); val my = dy.coerceIn(-r.top, 1f - r.bottom)
                            Rect(r.left + mx, r.top + my, r.right + mx, r.bottom + my)
                        }
                        else -> return@detectDragGestures
                    }
                    // Rapport imposé : la hauteur suit la largeur
                    if (ratio > 0f && mode in 0..3) {
                        val targetH = (n.width * w / ratio) / h
                        n = if (mode < 2) Rect(n.left, (n.bottom - targetH).coerceAtLeast(0f), n.right, n.bottom)
                        else Rect(n.left, n.top, n.right, (n.top + targetH).coerceAtMost(1f))
                        if (abs(n.height - targetH) > 0.001f) return@detectDragGestures // bord de l'image atteint
                    }
                    onCrop(n)
                },
            )
        }) {
            val r = crop
            val rect = Rect(left + r.left * w, top + r.top * h, left + r.right * w, top + r.bottom * h)
            val shade = Color(0x99000000)
            // Assombrir l'extérieur du cadre
            drawRect(shade, Offset(left, top), Size(w, rect.top - top))
            drawRect(shade, Offset(left, rect.bottom), Size(w, top + h - rect.bottom))
            drawRect(shade, Offset(left, rect.top), Size(rect.left - left, rect.height))
            drawRect(shade, Offset(rect.right, rect.top), Size(left + w - rect.right, rect.height))
            if (editable) {
                drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(2.dp.toPx()))
                // Tiers (composition)
                for (k in 1..2) {
                    drawLine(Color.White.copy(alpha = 0.4f), Offset(rect.left + rect.width * k / 3, rect.top), Offset(rect.left + rect.width * k / 3, rect.bottom), 1f)
                    drawLine(Color.White.copy(alpha = 0.4f), Offset(rect.left, rect.top + rect.height * k / 3), Offset(rect.right, rect.top + rect.height * k / 3), 1f)
                }
                listOf(rect.topLeft, Offset(rect.right, rect.top), Offset(rect.left, rect.bottom), rect.bottomRight).forEach {
                    drawCircle(Color.White, 9.dp.toPx(), it)
                }
            }
        }
    }
}

@Composable
private fun rememberUpdatedRect(r: Rect) = androidx.compose.runtime.rememberUpdatedState(r)
