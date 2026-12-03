package app.pellicule.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.Cleaner
import app.pellicule.data.Media
import app.pellicule.data.formatBytes

private fun CleanKind.icon(): ImageVector = when (this) {
    CleanKind.SIMILAR -> Icons.Rounded.BurstMode
    CleanKind.EXACT -> Icons.Rounded.ContentCopy
    CleanKind.BLURRY -> Icons.Rounded.BlurOn
    CleanKind.BIG_VIDEOS -> Icons.Rounded.VideoFile
    CleanKind.SCREENSHOTS -> Icons.Rounded.Screenshot
}

/** Ce que la catégorie propose : groupes (semblables, copies) ou simple liste. */
private fun MainViewModel.CleanReport.groups(kind: CleanKind): List<Cleaner.Group>? = when (kind) {
    CleanKind.SIMILAR -> similar
    CleanKind.EXACT -> exact
    else -> null
}

private fun MainViewModel.CleanReport.list(kind: CleanKind): List<Media> = when (kind) {
    CleanKind.SIMILAR -> similar.flatMap { it.others }
    CleanKind.EXACT -> exact.flatMap { it.others }
    CleanKind.BLURRY -> blurry
    CleanKind.BIG_VIDEOS -> bigVideos
    CleanKind.SCREENSHOTS -> oldScreenshots
}

private fun count(n: Int, one: String, many: String) = "$n " + if (n > 1) many else one

/** « Nettoyer » : ce qui pourrait partir, par catégorie. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val report by vm.clean.collectAsState()
    val all by vm.repo.all.collectAsState()
    // Recalculé à chaque changement de la galerie (après une suppression, par exemple)
    LaunchedEffect(all) { vm.scanClean() }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } },
            title = { Text("Nettoyer") },
        )
        val r = report
        if (r == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                val total = CleanKind.entries.sumOf { k -> r.list(k).sumOf { it.size } }
                Text(if (total > 0) "Jusqu'à ${formatBytes(total)} à libérer" else "Rien à nettoyer pour l'instant",
                    fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Text("Rien n'est supprimé sans ton accord : tu revois chaque suggestion, puis tout passe par la corbeille (30 jours pour changer d'avis).",
                    fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
                if (r.analyzed < r.total) Text("Analyse des photos en cours (${r.analyzed} sur ${r.total}) : d'autres photos semblables ou floues apparaîtront ensuite.",
                    fontSize = 13.sp, color = c.primary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Spacer(Modifier.height(12.dp))
            }
            items(CleanKind.entries.toList(), key = { it.name }) { k ->
                val items = r.list(k)
                val enabled = items.isNotEmpty()
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.surfaceContainerLow).clickable(enabled = enabled) { vm.push(Screen.CleanList(k)) }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(k.icon(), null, tint = if (enabled) c.primary else c.outline)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(k.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = if (enabled) c.onSurface else c.outline)
                        Text(if (enabled) {
                            val what = when (k) {
                                CleanKind.SIMILAR, CleanKind.EXACT -> count(r.groups(k)!!.size, "groupe", "groupes") + " · " + count(items.size, "en trop", "en trop")
                                CleanKind.BIG_VIDEOS -> count(items.size, "vidéo", "vidéos")
                                else -> count(items.size, "photo", "photos")
                            }
                            "$what · ${formatBytes(items.sumOf { it.size })}"
                        } else k.hint, fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    if (enabled) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.onSurfaceVariant)
                }
            }
        }
    }
}

/** Revue d'une catégorie : on coche ce qui part à la corbeille. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanListScreen(vm: MainViewModel, kind: CleanKind) {
    val c = MaterialTheme.colorScheme
    val report by vm.clean.collectAsState()
    val all by vm.repo.all.collectAsState()
    LaunchedEffect(all) { vm.scanClean() }
    val r = report
    val groups = r?.groups(kind)
    val items = r?.list(kind).orEmpty()
    // Semblables et copies : on propose déjà celles en trop ; le reste, c'est à toi de choisir
    var chosen by remember(kind, r) { mutableStateOf(if (groups != null) items.map { it.id }.toSet() else emptySet()) }
    val picked = items.filter { it.id in chosen } + (groups?.map { it.keep }?.filter { it.id in chosen } ?: emptyList())
    fun toggle(m: Media) { chosen = if (m.id in chosen) chosen - m.id else chosen + m.id }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } },
            title = { Text(kind.title) },
            actions = {
                if (groups == null && items.isNotEmpty()) TextButton(onClick = {
                    chosen = if (chosen.size == items.size) emptySet() else items.map { it.id }.toSet()
                }) { Text(if (chosen.size == items.size) "Aucune" else "Tout cocher") }
            },
        )
        Text(kind.hint + if (groups != null) " Touche une photo pour changer ton choix, appui long pour la voir en grand." else " Appui long pour voir en grand.",
            fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Box(Modifier.weight(1f)) {
            when {
                r == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                items.isEmpty() -> EmptyState(kind.icon(), "Rien à nettoyer ici")
                groups != null -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(groups, key = { it.keep.id }) { g ->
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(count(g.all.size, "photo", "photos") + " · " + formatBytes(g.all.sumOf { it.size }), fontSize = 13.sp, color = c.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(g.all, key = { it.id }) { m ->
                                    Box(Modifier.size(132.dp).combinedClickable(onClick = { toggle(m) }, onLongClick = { vm.open(g.all, m) })) {
                                        Thumb(m, selected = m.id in chosen, selecting = true, corner = 12)
                                        if (m.id == g.keep.id && m.id !in chosen) Surface(color = Color(0xCC000000), shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
                                            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Gardée", color = Color.White, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(items, key = { it.id }) { m ->
                        Box(Modifier.combinedClickable(onClick = { toggle(m) }, onLongClick = { vm.open(items, m) })) {
                            Thumb(m, selected = m.id in chosen, selecting = true)
                            if (kind == CleanKind.BIG_VIDEOS) Text(formatBytes(m.size), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000), RoundedCornerShape(topEnd = 8.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                        }
                    }
                }
            }
        }
        if (picked.isNotEmpty()) Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(count(picked.size, "élément", "éléments") + " · " + formatBytes(picked.sumOf { it.size }), modifier = Modifier.weight(1f), color = c.onSurface)
                Button(onClick = { vm.trash(picked) }) { Text("Mettre à la corbeille") }
            }
        }
    }
}
