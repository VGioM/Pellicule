package app.pellicule

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.pellicule.ai.Indexer
import app.pellicule.ai.Models
import app.pellicule.ai.Search
import app.pellicule.data.Geocoder
import app.pellicule.data.MediaRepo
import app.pellicule.data.Store
import app.pellicule.update.Updater
import app.pellicule.vault.Vault
import app.pellicule.work.IndexWorker
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PelliculeApp : Application(), SingletonImageLoader.Factory {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var store: Store; private set
    lateinit var repo: MediaRepo; private set
    lateinit var updater: Updater; private set
    lateinit var vault: Vault; private set

    /** Modèles d'IA et analyse : chargés seulement quand on s'en sert. */
    val models by lazy { Models(this) }
    /** Albums à soi (des listes de photos, rien n'est déplacé). */
    val lanShare by lazy { app.pellicule.data.LanShare(this, repo) }
    val albums by lazy { app.pellicule.data.UserAlbums(java.io.File(filesDir, "albums.json")) }
    val geocoder by lazy { assets.open("cities.dat").use { Geocoder.load(it) } }
    val indexer by lazy { Indexer(this, models) { geocoder } }
    val search by lazy { Search(models, indexer) }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).components { add(VideoFrameDecoder.Factory()) }.build()

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        repo = MediaRepo(this, scope)
        updater = Updater(this)
        vault = Vault(this)
        vault.clearOpened()
        // Dossier verrouillé : fermé dès qu'on quitte l'appli
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { vault.clearOpened() }
            override fun onStop(owner: LifecycleOwner) { vault.onAppHidden() }
        })
        IndexWorker.schedule(this)
        scope.launch { if (store.autoCheckUpdates.value) updater.check() }
    }
}
