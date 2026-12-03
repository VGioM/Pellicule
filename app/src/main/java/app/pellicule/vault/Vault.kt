package app.pellicule.vault

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pellicule.data.Media


import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Une photo ou vidéo du dossier verrouillé (nom, album d'origine et date chiffrés avec le reste). */
data class VaultItem(val id: String, val name: String, val originalPath: String, val size: Long, val added: Long,
                     val mime: String = "image/jpeg", val date: Long = added) {
    val isVideo: Boolean get() = mime.startsWith("video/")
}

/**
 * Dossier verrouillé : photos et vidéos chiffrées dans l'espace privé de l'appli (invisibles des autres
 * applis et de la galerie ; effacées si on désinstalle Pellicule).
 *
 * - Une clé maîtresse aléatoire chiffre tout ; elle n'est jamais écrite en clair.
 * - Le code (PIN) la protège via PBKDF2 ; l'empreinte, via une clé du coffre matériel d'Android
 *   utilisable seulement après authentification biométrique.
 * - Après 5 codes faux, attente croissante (30 s, 1 min, 2 min… jusqu'à 1 h).
 */
class Vault(private val context: Context) {

    sealed interface State {
        data object NotSetUp : State
        data object Locked : State
        data class Unlocked(val items: List<VaultItem>) : State
    }

    private val dir = File(context.filesDir, "vault")
    private val keysFile = File(dir, "keys.json")
    private val indexFile = File(dir, "index.bin")
    private val dataDir = File(dir, "data")
    private val thumbDir = File(dir, "thumbs")
    /** Fichiers déchiffrés pour être ouverts par une autre appli (effacés au retour dans Fichiers). */
    val openDir = File(context.cacheDir, "dossier-ouvert")

    private val lock = Mutex()
    @Volatile private var key: ByteArray? = null

    private val _state = MutableStateFlow(if (keysFile.exists()) State.Locked else State.NotSetUp)
    val state: StateFlow<State> = _state.asStateFlow()

    // ---------------------------------------------------------------- Création, déverrouillage

    suspend fun create(pin: String) = withContext(Dispatchers.Default) {
        lock.withLock {
            if (keysFile.exists()) throw IOException("Le coffre existe déjà")
            dir.mkdirs(); dataDir.mkdirs(); thumbDir.mkdirs()
            val master = VaultCrypto.newKey()
            val salt = VaultCrypto.newSalt()
            val kek = VaultCrypto.deriveKey(pin.toCharArray(), salt)
            writeKeys(JSONObject()
                .put("salt", b64(salt)).put("iter", VaultCrypto.PBKDF2_ITERATIONS)
                .put("pin", b64(VaultCrypto.seal(master, kek))).put("fails", 0).put("until", 0))
            key = master
            saveIndex(emptyList())
            _state.value = State.Unlocked(emptyList())
        }
    }

    /** Temps d'attente restant avant un nouvel essai (ms), après trop d'erreurs. */
    fun waitMs(): Long = (readKeys()?.optLong("until") ?: 0L).minus(System.currentTimeMillis()).coerceAtLeast(0)

    /** Vrai si le code est bon (le coffre est alors ouvert). */
    suspend fun unlock(pin: String): Boolean = withContext(Dispatchers.Default) {
        lock.withLock {
            val k = readKeys() ?: return@withLock false
            if (waitMs() > 0) return@withLock false
            val kek = VaultCrypto.deriveKey(pin.toCharArray(), unb64(k.getString("salt")), k.optInt("iter", VaultCrypto.PBKDF2_ITERATIONS))
            val master = runCatching { VaultCrypto.open(unb64(k.getString("pin")), kek) }.getOrNull()
            if (master == null) {
                val fails = k.optInt("fails") + 1
                k.put("fails", fails)
                if (fails >= 5) k.put("until", System.currentTimeMillis() + (30_000L shl (fails - 5).coerceAtMost(7)).coerceAtMost(3_600_000L))
                writeKeys(k)
                return@withLock false
            }
            k.put("fails", 0).put("until", 0); writeKeys(k)
            open(master)
            true
        }
    }

    fun failures(): Int = readKeys()?.optInt("fails") ?: 0

    private fun open(master: ByteArray) {
        key = master
        _state.value = State.Unlocked(loadIndex())
    }

    /** Vrai pendant que le sélecteur d'Android est ouvert pour ajouter des fichiers : on ne verrouille pas. */
    @Volatile var holdOpen = false

    /** Départ de l'appli : verrouillage, sauf pendant un ajout par le sélecteur d'Android. */
    fun onAppHidden() { if (!holdOpen) lockNow() }

    fun lockNow() {
        key?.fill(0)
        key = null
        if (keysFile.exists()) _state.value = State.Locked
    }

    /** Efface les fichiers déchiffrés pour d'autres applis. */
    fun clearOpened() { openDir.deleteRecursively() }

    suspend fun changePin(old: String, new: String): Boolean = withContext(Dispatchers.Default) {
        lock.withLock {
            val k = readKeys() ?: return@withLock false
            val master = runCatching {
                VaultCrypto.open(unb64(k.getString("pin")), VaultCrypto.deriveKey(old.toCharArray(), unb64(k.getString("salt")), k.optInt("iter")))
            }.getOrNull() ?: return@withLock false
            val salt = VaultCrypto.newSalt()
            k.put("salt", b64(salt)).put("iter", VaultCrypto.PBKDF2_ITERATIONS)
                .put("pin", b64(VaultCrypto.seal(master, VaultCrypto.deriveKey(new.toCharArray(), salt))))
            writeKeys(k)
            true
        }
    }

    // ---------------------------------------------------------------- Empreinte

    val biometricEnabled: Boolean get() = readKeys()?.has("bio") == true

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun bioKey(create: Boolean): SecretKey? {
        val ks = keystore()
        (ks.getKey(BIO_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(BIO_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
            .build())
        return gen.generateKey()
    }

    /** Chiffreur à faire valider par l'empreinte, pour activer le déverrouillage biométrique. */
    fun bioEncryptCipher(): Cipher? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, bioKey(create = true)) }
    }.getOrNull()

    /** Déchiffreur à faire valider par l'empreinte ; null si l'empreinte a changé (on repasse au code). */
    fun bioDecryptCipher(): Cipher? {
        val k = readKeys() ?: return null
        val bio = k.optJSONObject("bio") ?: return null
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, bioKey(create = false), GCMParameterSpec(128, unb64(bio.getString("iv")))) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            disableBiometric(); null
        } catch (e: Exception) {
            null
        }
    }

    /** Après validation de l'empreinte : la clé maîtresse est aussi protégée par elle. */
    fun enableBiometric(cipher: Cipher): Boolean {
        val master = key ?: return false
        return runCatching {
            val ct = cipher.doFinal(master)
            val k = readKeys()!!
            k.put("bio", JSONObject().put("iv", b64(cipher.iv)).put("ct", b64(ct)))
            writeKeys(k)
        }.isSuccess
    }

    fun disableBiometric() {
        readKeys()?.let { it.remove("bio"); writeKeys(it) }
        runCatching { keystore().deleteEntry(BIO_ALIAS) }
    }

    suspend fun unlockWithBiometric(cipher: Cipher): Boolean = withContext(Dispatchers.Default) {
        lock.withLock {
            val bio = readKeys()?.optJSONObject("bio") ?: return@withLock false
            val master = runCatching { cipher.doFinal(unb64(bio.getString("ct"))) }.getOrNull() ?: return@withLock false
            open(master)
            true
        }
    }

    // ---------------------------------------------------------------- Contenu

    private fun requireKey() = key ?: throw IOException("Le coffre est verrouillé")

    private fun items(): List<VaultItem> = (state.value as? State.Unlocked)?.items.orEmpty()

    /**
     * Chiffre des photos de la galerie dans le dossier verrouillé. Renvoie celles qui y sont bien
     * (leurs originaux sont ensuite supprimés de la galerie, après confirmation d'Android).
     */
    suspend fun addMedia(items: List<Media>, onProgress: (Int) -> Unit = {}): List<Media> = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        items.filterIndexed { i, m ->
            onProgress(i)
            add(m.name, m.relativePath, m.size, m.mime, m.date, { cr.openInputStream(m.uri) ?: throw IOException("Fichier illisible") },
                thumbSource = { runCatching { cr.loadThumbnail(m.uri, android.util.Size(512, 512), null) }.getOrNull() }) != null
        }
    }

    private suspend fun add(name: String, origin: String, size: Long, mime: String, date: Long, open: () -> InputStream, thumbSource: () -> Bitmap?): VaultItem? = lock.withLock {
        val k = requireKey()
        dataDir.mkdirs(); thumbDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val out = File(dataDir, id)
        try {
            var written = 0L
            open().use { input -> out.outputStream().buffered().use { VaultCrypto.encrypt(input, it, k, onBytes = { n -> written += n }) } }
            thumbSource()?.let { bmp ->
                val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
                File(thumbDir, id).writeBytes(VaultCrypto.encryptBytes(bytes, k))
            }
            val item = VaultItem(id, name, origin, if (size >= 0) size else written, System.currentTimeMillis(), mime, date)
            val list = items() + item
            saveIndex(list)
            _state.value = State.Unlocked(list)
            item
        } catch (e: Exception) {
            out.delete(); File(thumbDir, id).delete()
            null
        }
    }

    suspend fun thumb(item: VaultItem): ByteArray? = withContext(Dispatchers.IO) {
        val f = File(thumbDir, item.id)
        if (!f.exists()) return@withContext null
        runCatching { VaultCrypto.decryptBytes(f.readBytes(), requireKey()) }.getOrNull()
    }

    /** Contenu en mémoire (photos affichées dans l'appli). */
    suspend fun read(item: VaultItem): ByteArray = withContext(Dispatchers.IO) {
        ByteArrayOutputStream().also { out -> File(dataDir, item.id).inputStream().buffered().use { VaultCrypto.decrypt(it, out, requireKey()) } }.toByteArray()
    }

    /** Copie en clair, pour l'ouvrir dans une autre appli (effacée au retour dans Fichiers). */
    suspend fun decryptForOpening(item: VaultItem): File = withContext(Dispatchers.IO) {
        openDir.mkdirs()
        val target = File(openDir, item.name)
        target.outputStream().use { out -> File(dataDir, item.id).inputStream().buffered().use { VaultCrypto.decrypt(it, out, requireKey()) } }
        target
    }

    /** Remet des éléments dans la galerie, dans leur album d'origine (sinon « Pictures/Pellicule »), avec leur date. */
    suspend fun export(selected: List<VaultItem>): Int = withContext(Dispatchers.IO) {
        var n = 0
        lock.withLock {
            val k = requireKey()
            val cr = context.contentResolver
            for (item in selected) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, item.name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, item.mime)
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, item.originalPath.ifBlank { "Pictures/Pellicule/" })
                    put(android.provider.MediaStore.MediaColumns.DATE_TAKEN, item.date)
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = if (item.isVideo) android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val dst = cr.insert(collection, values) ?: throw IOException("${item.name} : impossible de le remettre")
                try {
                    cr.openOutputStream(dst)!!.use { o -> File(dataDir, item.id).inputStream().buffered().use { VaultCrypto.decrypt(it, o, k) } }
                    cr.update(dst, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    cr.delete(dst, null, null); throw IOException("${item.name} : ${e.message}")
                }
                File(dataDir, item.id).delete(); File(thumbDir, item.id).delete()
                n++
                val list = items().filter { it.id != item.id }
                saveIndex(list)
                _state.value = State.Unlocked(list)
            }
        }
        n
    }

    suspend fun delete(selected: List<VaultItem>) = withContext(Dispatchers.IO) {
        lock.withLock {
            requireKey()
            selected.forEach { File(dataDir, it.id).delete(); File(thumbDir, it.id).delete() }
            val list = items().filter { i -> selected.none { it.id == i.id } }
            saveIndex(list)
            _state.value = State.Unlocked(list)
        }
    }

    suspend fun rename(item: VaultItem, name: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = items().map { if (it.id == item.id) it.copy(name = name) else it }
            saveIndex(list)
            _state.value = State.Unlocked(list)
        }
    }

    /** Supprime le coffre et tout son contenu (code oublié). */
    fun destroy() {
        lockNow()
        disableBiometric()
        dir.deleteRecursively()
        clearOpened()
        _state.value = State.NotSetUp
    }

    // ---------------------------------------------------------------- Index et clés

    private fun saveIndex(list: List<VaultItem>) {
        val json = JSONArray().apply {
            list.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("from", it.originalPath).put("size", it.size).put("at", it.added)
                .put("mime", it.mime).put("date", it.date)) }
        }
        val tmp = File(dir, "index.tmp")
        tmp.writeBytes(VaultCrypto.seal(json.toString().toByteArray(), requireKey()))
        if (!tmp.renameTo(indexFile)) { indexFile.delete(); tmp.renameTo(indexFile) }
    }

    private fun loadIndex(): List<VaultItem> {
        if (!indexFile.exists()) return emptyList()
        val a = JSONArray(String(VaultCrypto.open(indexFile.readBytes(), requireKey())))
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            VaultItem(o.getString("id"), o.getString("name"), o.optString("from"), o.optLong("size"), o.optLong("at"),
                o.optString("mime", "image/jpeg"), o.optLong("date", o.optLong("at")))
        }.filter { File(dataDir, it.id).exists() }.sortedByDescending { it.added }
    }

    private fun readKeys(): JSONObject? = runCatching { JSONObject(keysFile.readText()) }.getOrNull()

    private fun writeKeys(o: JSONObject) {
        dir.mkdirs()
        val tmp = File(dir, "keys.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(keysFile)) { keysFile.delete(); tmp.renameTo(keysFile) }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    companion object {
        private const val BIO_ALIAS = "pellicule-dossier-empreinte"
    }
}
