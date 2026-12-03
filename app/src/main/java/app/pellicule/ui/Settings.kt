package app.pellicule.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.BuildConfig
import app.pellicule.data.MediaOps
import app.pellicule.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = c.onSurface)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = c.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ai by vm.store.ai.collectAsState()
    val memories by vm.store.memories.collectAsState()
    val auto by vm.store.autoCheckUpdates.collectAsState()
    val update by vm.app.updater.state.collectAsState()
    val index by vm.app.indexer.state.collectAsState()
    val version by vm.app.indexer.version.collectAsState()
    val all by vm.repo.all.collectAsState()
    val indexed by produceState(0, version, index.running) { value = withContext(Dispatchers.IO) { vm.app.indexer.indexedCount() } }
    var confirmClear by remember { mutableStateOf(false) }
    val manage = MediaOps.canManageMedia(context)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } }, title = { Text("Réglages") })
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                SectionTitle("Ordinateur")
                Row(Modifier.fillMaxWidth().clickable { vm.push(Screen.WifiShare) }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Column {
                        Text("Partage Wi-Fi avec un ordinateur", fontSize = 16.sp, color = c.onSurface)
                        Text("Sauvegarde tes photos sur l'ordinateur, ou envoie-en sur le téléphone, depuis un navigateur, sans câble ni Internet.",
                            fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                }
                SectionTitle("Analyse sur le téléphone")
                SwitchRow("Recherche par le contenu, personnes et choses",
                    "Les photos sont analysées par des modèles d'IA intégrés à Pellicule. Rien ne quitte le téléphone.", ai) { on ->
                    vm.store.setAi(on)
                    if (on) vm.startIndexing() else { vm.stopIndexing(); vm.refreshInsights() }
                }
                if (ai) Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    val total = all.orEmpty().size
                    Text(if (index.running) "Analyse en cours : ${index.done} sur ${index.total}" else "$indexed sur $total photos et vidéos analysées",
                        fontSize = 14.sp, color = c.onSurface)
                    if (total > 0) LinearProgressIndicator({ (if (index.running) index.done.toFloat() / index.total.coerceAtLeast(1) else indexed.toFloat() / total).coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    Text("Elle avance quand Pellicule est ouvert, et sinon quand le téléphone charge. Les nouvelles photos sont analysées au fur et à mesure.",
                        fontSize = 13.sp, color = c.onSurfaceVariant)
                    Row {
                        TextButton(onClick = { vm.startIndexing() }, enabled = !index.running) { Text("Analyser maintenant") }
                        TextButton(onClick = { confirmClear = true }) { Text("Effacer l'analyse", color = c.error) }
                    }
                }
                SectionTitle("Affichage")
                SwitchRow("Souvenirs", "« Il y a 1 an » en haut de la chronologie", memories) { vm.store.setMemories(it) }
                Text("Pour masquer un dossier de la chronologie (autocollants, captures d'une appli…) : Albums › ⋮ sur le dossier.",
                    fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                // Android 12 et plus : sur Android 11, la confirmation reste obligatoire
                if (Build.VERSION.SDK_INT >= 31) {
                    SectionTitle("Suppression et favoris")
                    Row(Modifier.fillMaxWidth().clickable {
                        runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}"))) }
                    }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Column {
                            Text("Gestion des médias", fontSize = 16.sp, color = c.onSurface)
                            Text(if (manage) "Autorisée : plus de confirmation à chaque suppression ou favori"
                            else "Android demande une confirmation à chaque suppression ou favori. Touche ici pour autoriser Pellicule à le faire directement.",
                                fontSize = 13.sp, color = c.onSurfaceVariant)
                        }
                    }
                }
                SectionTitle("Mises à jour de Pellicule")
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Version ${BuildConfig.VERSION_NAME}", fontSize = 16.sp, color = c.onSurface)
                        Text(when (val u = update) {
                            Updater.State.UpToDate -> "Pellicule est à jour."
                            is Updater.State.Error -> "Vérification impossible : ${u.message}"
                            is Updater.State.Available -> u.note ?: "Version ${u.release.version} disponible"
                            else -> "Depuis les versions publiées sur GitHub"
                        }, fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    when (val u = update) {
                        Updater.State.Checking, Updater.State.Installing -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        is Updater.State.Downloading -> Text("${(u.progress * 100).toInt()} %", color = c.primary)
                        is Updater.State.Available -> TextButton(onClick = { vm.installUpdate(u.release) }) { Text("Installer") }
                        else -> TextButton(onClick = vm::checkUpdate) { Text("Rechercher") }
                    }
                }
                // Où en est l'installation : barre et pourcentage, puis confirmation d'Android
                when (val u = update) {
                    is Updater.State.Downloading -> Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                        Text("Téléchargement de la version ${u.release.version} : ${(u.progress * 100).toInt()} %", fontSize = 13.sp, color = c.primary)
                        LinearProgressIndicator({ u.progress }, Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                    Updater.State.Installing -> Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Installation… confirme dans la fenêtre d'Android si elle s'affiche.", fontSize = 13.sp, color = c.primary)
                    }
                    else -> {}
                }
                // Ce qu'apporte la mise à jour (toutes les versions depuis celle installée)
                (update as? Updater.State.Available)?.release?.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                        Text("Ce qu'apporte la mise à jour", fontSize = 13.sp, color = c.primary)
                        Text(notes.replace(Regex("(?m)^- "), "• "), fontSize = 14.sp, color = c.onSurface, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                SwitchRow("Vérifier à l'ouverture", null, auto) { vm.store.setAutoCheckUpdates(it) }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("Pellicule ne contient ni publicité ni pistage. Tes photos ne quittent jamais le téléphone : l'analyse (contenu, visages, " +
                    "lieux) se fait entièrement dessus. Internet ne sert qu'à vérifier et télécharger les mises à jour de Pellicule (sur GitHub).\n\n" +
                    "Modèles et données : MobileCLIP (Apple), YuNet (MIT) et SFace (Apache 2.0) d'OpenCV, villes GeoNames (CC BY 4.0), fond de carte Natural Earth (domaine public), lecture du texte PaddleOCR (Apache 2.0).",
                    fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Effacer l'analyse ?") },
        text = { Text("Personnes (et leurs noms), lieux et recherche par le contenu seront effacés. Les photos ne sont pas touchées. L'analyse recommencera si elle reste activée.") },
        confirmButton = { TextButton(onClick = {
            confirmClear = false
            scope.launch { vm.stopIndexing(); vm.app.indexer.clear(); vm.refreshInsights() }
        }) { Text("Effacer", color = c.error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
    )
}
