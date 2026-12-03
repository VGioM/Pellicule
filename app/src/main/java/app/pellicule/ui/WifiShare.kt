package app.pellicule.ui

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Partage Wi-Fi : ouvert seulement tant que cet écran est affiché (écran gardé allumé).
 * L'ordinateur ouvre l'adresse et tape le code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WifiShareScreen(vm: MainViewModel) {
    val share = vm.app.lanShare
    val status by share.status.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(Unit) {
        share.start()
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { share.stop(); activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Partage Wi-Fi") }, navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (status.running) {
                Text("Sur l'ordinateur, ouvre un navigateur à cette adresse :", modifier = Modifier.padding(top = 12.dp))
                SelectionContainer {
                    Text(status.address.orEmpty(), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = c.primary, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 12.dp))
                }
                Text("puis tape ce code :")
                Text(status.code.chunked(3).joinToString(" "), fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 12.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh).padding(horizontal = 20.dp, vertical = 6.dp))
                Text("Connexion chiffrée (HTTPS). La première fois, le navigateur affiche un avertissement, car le certificat est créé par le téléphone et pas par une autorité : " +
                    "choisis « Paramètres avancés » puis « Continuer vers… » (Firefox : « Accepter le risque et poursuivre »).",
                    fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                Text("Pour vérifier que c'est bien ton téléphone, l'empreinte du certificat (cadenas › certificat) doit commencer par :",
                    fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                Text(status.fingerprint.split(':').take(8).joinToString(":"), fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = c.primary)
                status.activity?.let { a ->
                    Text(a, color = c.primary, modifier = Modifier.padding(top = 8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("Depuis l'ordinateur : parcourir les photos, tout télécharger, une sélection, ou seulement les nouvelles depuis la dernière fois (en qualité d'origine, dans un .zip rangé par album). " +
                    "Tu peux aussi glisser des photos et vidéos de l'ordinateur : elles arrivent dans l'album « Pellicule ».", fontSize = 14.sp, color = c.onSurfaceVariant)
                Text("L'ordinateur doit être sur le même Wi-Fi. Rien ne passe par Internet, et tout ce qui circule (code, photos) est chiffré. Le partage s'arrête dès que tu quittes cet écran ; l'écran reste allumé en attendant.",
                    fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            } else {
                Text(status.error ?: "Démarrage…", modifier = Modifier.padding(top = 24.dp))
                Button(onClick = { share.start() }, modifier = Modifier.padding(top = 16.dp)) { Text("Réessayer") }
            }
        }
    }
}
