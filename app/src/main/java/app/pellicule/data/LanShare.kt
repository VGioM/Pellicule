package app.pellicule.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Petits calculs du partage Wi-Fi, sans Android (testés). */
object LanHttp {
    data class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>) {
        fun cookie(name: String): String? = headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
    }

    /** Lit la ligne de requête et les en-têtes (null si la connexion est fermée ou la requête illisible). */
    fun readRequest(input: InputStream): Request? {
        val lines = ArrayList<String>()
        val sb = StringBuilder()
        var total = 0
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (++total > 16_384) return null // en-têtes trop longs
            if (c == '\n'.code) {
                val line = sb.toString().trimEnd('\r'); sb.clear()
                if (line.isEmpty()) break
                lines += line
            } else sb.append(c.toChar())
        }
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size < 2) return null
        val target = first[1]
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        return Request(first[0].uppercase(), URLDecoder.decode(target.substringBefore('?'), "UTF-8"), parseQuery(target.substringAfter('?', "")), headers)
    }

    fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.isNotBlank() }.associate { kv ->
        URLDecoder.decode(kv.substringBefore('='), "UTF-8") to URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
    }

    /** Nom de fichier sûr (pas de dossier, pas de caractères interdits sous Windows). */
    fun safeName(name: String): String = (name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().trimStart('.').takeIf { n -> n.any { it.isLetterOrDigit() } } ?: "fichier").take(180)

    /** Noms uniques dans une archive : « photo.jpg », « photo (2).jpg »… */
    fun uniqueNames(names: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return names.map { n ->
            val key = n.lowercase()
            val count = (seen[key] ?: 0) + 1
            seen[key] = count
            if (count == 1) n else {
                val dot = n.lastIndexOf('.').takeIf { it > n.lastIndexOf('/') } ?: n.length
                n.substring(0, dot) + " ($count)" + n.substring(dot)
            }.also { seen[it.lowercase()] = 1 }
        }
    }

    /** Type d'un fichier envoyé depuis l'ordinateur, d'après son extension (null : refusé). */
    fun mimeOf(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "heic" -> "image/heic"; "heif" -> "image/heif"
        "gif" -> "image/gif"; "dng" -> "image/x-adobe-dng"; "avif" -> "image/avif"
        "mp4" -> "video/mp4"; "mov" -> "video/quicktime"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "3gp" -> "video/3gpp"
        else -> null
    }

    /** Essais de code : 5 erreurs de suite bloquent l'adresse une minute. */
    class Attempts(private val now: () -> Long = System::currentTimeMillis) {
        private val fails = HashMap<String, Pair<Int, Long>>()
        @Synchronized fun blocked(ip: String): Boolean = fails[ip]?.let { (n, t) -> n >= 5 && now() - t < 60_000 } == true
        @Synchronized fun failed(ip: String) { val (n, t) = fails[ip] ?: (0 to 0L); fails[ip] = (if (now() - t > 60_000) 1 else n + 1) to now() }
        @Synchronized fun succeeded(ip: String) { fails.remove(ip) }
    }
}

/**
 * Partage Wi-Fi : un petit serveur web sur le téléphone, ouvert seulement pendant que l'écran
 * « Partage Wi-Fi » est affiché. L'ordinateur, sur le même réseau, ouvre l'adresse dans un navigateur
 * et tape le code affiché sur le téléphone. Rien ne passe par Internet.
 */
class LanShare(private val context: Context, private val repo: MediaRepo) {
    /** [fingerprint] : empreinte du certificat (pour vérifier dans le navigateur qu'on parle bien au téléphone). */
    data class Status(val running: Boolean = false, val address: String? = null, val code: String = "", val activity: String? = null,
                      val error: String? = null, val fingerprint: String = "")

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private var server: ServerSocket? = null
    private var pool = Executors.newFixedThreadPool(6)
    private val tokens = ConcurrentHashMap.newKeySet<String>()
    private val attempts = LanHttp.Attempts()
    private val random = SecureRandom()

    /** Adresse IPv4 du téléphone sur le Wi-Fi (null : pas de Wi-Fi). */
    fun wifiAddress(): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.let { return it.hostAddress }
        }
        return null
    }

    /**
     * Chiffrement (HTTPS) : clé créée une fois dans le coffre de clés d'Android (jamais lisible, même par
     * Pellicule), avec un certificat signé par le téléphone lui-même. Renvoie le contexte TLS et l'empreinte.
     */
    private fun tls(): Pair<javax.net.ssl.SSLContext, String> {
        val alias = "pellicule-partage-wifi"
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(alias)) {
            val kpg = java.security.KeyPairGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            val now = System.currentTimeMillis()
            kpg.initialize(android.security.keystore.KeyGenParameterSpec.Builder(alias, android.security.keystore.KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(android.security.keystore.KeyProperties.DIGEST_NONE, android.security.keystore.KeyProperties.DIGEST_SHA256,
                    android.security.keystore.KeyProperties.DIGEST_SHA384, android.security.keystore.KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=Pellicule, O=Pellicule"))
                .setCertificateSerialNumber(java.math.BigInteger.valueOf(now))
                .setCertificateNotBefore(java.util.Date(now - 86_400_000L))
                .setCertificateNotAfter(java.util.Date(now + 20L * 365 * 86_400_000L))
                .build())
            kpg.generateKeyPair()
        }
        val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, null) }
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val der = ks.getCertificate(alias).encoded
        val fp = java.security.MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }
        return ctx to fp
    }

    @Synchronized
    fun start() {
        if (server != null) return
        val ip = wifiAddress() ?: run { _status.value = Status(error = "Pas de Wi-Fi : connecte le téléphone au même réseau que l'ordinateur."); return }
        val (ctx, fingerprint) = runCatching { tls() }.getOrElse {
            _status.value = Status(error = "Impossible de préparer le chiffrement : ${it.message}"); return
        }
        val socket = ctx.serverSocketFactory.createServerSocket() as javax.net.ssl.SSLServerSocket
        socket.reuseAddress = true
        // Port habituel s'il est libre, sinon un autre
        listOf(8443, 8444, 9443, 0).firstOrNull { p -> runCatching { socket.bind(InetSocketAddress(p)) }.isSuccess }
            ?: run { _status.value = Status(error = "Impossible d'ouvrir le partage sur ce réseau."); return }
        server = socket
        tokens.clear()
        if (pool.isShutdown) pool = Executors.newFixedThreadPool(6)
        val code = (100000 + random.nextInt(900000)).toString()
        _status.value = Status(true, "https://$ip:${socket.localPort}", code, fingerprint = fingerprint)
        Thread({
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { pool.execute { handle(client) } }.onFailure { runCatching { client.close() } }
            }
        }, "pellicule-wifi").start()
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        tokens.clear()
        pool.shutdownNow()
        _status.value = Status()
    }

    private fun activity(text: String?) { _status.value = _status.value.copy(activity = text) }

    private fun handle(client: Socket) {
        client.use { s ->
            s.soTimeout = 30_000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            val req = runCatching { LanHttp.readRequest(input) }.getOrNull() ?: return
            // Seulement le réseau local (box, Wi-Fi) : jamais une adresse d'Internet
            val from = s.inetAddress
            if (!(from.isSiteLocalAddress || from.isLoopbackAddress || from.isLinkLocalAddress)) return
            val ip = from.hostAddress ?: "?"
            runCatching { route(req, input, out, ip) }.onFailure { runCatching { text(out, 500, "Erreur : ${it.message}") } }
        }
    }

    private fun authorized(req: LanHttp.Request) = req.cookie("pk")?.let { it in tokens } == true

    private fun route(req: LanHttp.Request, input: InputStream, out: OutputStream, ip: String) {
        if (req.path == "/login" && req.method == "POST") {
            val body = readBody(input, req, 1024).toString(Charsets.UTF_8)
            val code = LanHttp.parseQuery(body)["code"].orEmpty()
            if (attempts.blocked(ip)) return html(out, 429, loginPage("Trop d'essais. Attends une minute."))
            if (code == _status.value.code) {
                attempts.succeeded(ip)
                val token = ByteArray(24).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
                tokens += token
                return redirect(out, "/", "pk=$token; Path=/; HttpOnly; Secure; SameSite=Strict")
            }
            attempts.failed(ip)
            return html(out, 403, loginPage("Code incorrect : regarde l'écran « Partage Wi-Fi » du téléphone."))
        }
        if (!authorized(req)) return if (req.path == "/") html(out, 200, loginPage(null)) else text(out, 401, "Code demandé")
        val all = repo.all.value.orEmpty()
        when {
            req.path == "/" -> html(out, 200, appPage())
            req.path == "/api/media" -> {
                val arr = JSONArray()
                all.forEach { m ->
                    arr.put(JSONObject().put("id", m.id).put("name", m.name).put("date", m.date).put("added", m.modified).put("size", m.size)
                        .put("album", m.bucket).put("video", m.isVideo))
                }
                send(out, 200, "application/json; charset=utf-8", arr.toString().toByteArray())
            }
            req.path.startsWith("/thumb/") -> {
                val m = all.firstOrNull { it.id == req.path.removePrefix("/thumb/").toLongOrNull() } ?: return text(out, 404, "Introuvable")
                val bmp = runCatching { context.contentResolver.loadThumbnail(m.uri, Size(320, 320), null) }.getOrNull() ?: return text(out, 404, "Pas d'aperçu")
                val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it); bmp.recycle() }.toByteArray()
                send(out, 200, "image/jpeg", bytes, extra = "Cache-Control: private, max-age=86400\r\n")
            }
            req.path.startsWith("/file/") -> {
                val m = all.firstOrNull { it.id == req.path.removePrefix("/file/").toLongOrNull() } ?: return text(out, 404, "Introuvable")
                activity("Envoi de ${m.name}")
                context.contentResolver.openInputStream(m.uri)?.use { src ->
                    val name = LanHttp.safeName(m.name)
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: ${m.mime}\r\n" + (if (m.size > 0) "Content-Length: ${m.size}\r\n" else "") +
                        "Content-Disposition: attachment; filename*=UTF-8''${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}\r\nConnection: close\r\n\r\n").toByteArray())
                    src.copyTo(out, 1 shl 16)
                }
                activity(null)
            }
            req.path == "/zip" && req.method == "POST" -> {
                val form = LanHttp.parseQuery(readBody(input, req, 8 shl 20).toString(Charsets.UTF_8))
                val ids = form["ids"].orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
                val chosen = all.filter { it.id in ids }.sortedBy { it.date }
                zip(out, chosen, form["name"]?.let { LanHttp.safeName(it) } ?: "Pellicule")
            }
            req.path == "/upload" && req.method == "PUT" -> {
                val name = LanHttp.safeName(req.query["name"].orEmpty())
                val mime = LanHttp.mimeOf(name) ?: return text(out, 415, "Seules les photos et vidéos sont acceptées")
                val saved = saveUpload(name, mime, input, req.headers["content-length"]?.toLongOrNull() ?: return text(out, 411, "Taille manquante"))
                repo.scheduleReload()
                text(out, if (saved) 200 else 500, if (saved) "OK" else "Enregistrement impossible")
            }
            else -> text(out, 404, "Introuvable")
        }
    }

    /** Archive zip envoyée au fil de l'eau (photos déjà compressées : pas de recompression). */
    private fun zip(out: OutputStream, items: List<Media>, name: String) {
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"$name.zip\"\r\nConnection: close\r\n\r\n").toByteArray())
        val names = LanHttp.uniqueNames(items.map { LanHttp.safeName(it.bucket.ifBlank { "Photos" }) + "/" + LanHttp.safeName(it.name) })
        ZipOutputStream(out.buffered(1 shl 16)).use { z ->
            z.setLevel(Deflater.NO_COMPRESSION)
            items.forEachIndexed { i, m ->
                activity("Envoi de l'archive : ${i + 1} sur ${items.size}")
                val src = runCatching { context.contentResolver.openInputStream(m.uri) }.getOrNull() ?: return@forEachIndexed
                src.use {
                    z.putNextEntry(ZipEntry(names[i]).apply { time = m.date.takeIf { d -> d > 0 } ?: m.modified })
                    it.copyTo(z, 1 shl 16)
                    z.closeEntry()
                }
            }
        }
        activity(null)
    }

    /** Fichier envoyé depuis l'ordinateur : rangé dans Images/Pellicule ou Films/Pellicule. */
    private fun saveUpload(name: String, mime: String, input: InputStream, length: Long): Boolean {
        val video = mime.startsWith("video/")
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Pellicule")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: return false
        activity("Réception de $name")
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { dst ->
                val buf = ByteArray(1 shl 16); var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) error("Envoi interrompu")
                    dst.write(buf, 0, n); left -= n
                }
            } ?: error("Écriture impossible")
        }.isSuccess
        if (ok) context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        else context.contentResolver.delete(uri, null, null)
        activity(null)
        return ok
    }

    private fun readBody(input: InputStream, req: LanHttp.Request, max: Int): ByteArray {
        val len = req.headers["content-length"]?.toIntOrNull()?.coerceIn(0, max) ?: 0
        val buf = ByteArray(len); var off = 0
        while (off < len) { val n = input.read(buf, off, len - off); if (n < 0) break; off += n }
        return buf.copyOf(off)
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, extra: String = "") {
        val reason = mapOf(200 to "OK", 302 to "Found", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 411 to "Length Required",
            415 to "Unsupported Media Type", 429 to "Too Many Requests", 500 to "Internal Server Error")[code] ?: "OK"
        out.write(("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n$extra" +
            "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }

    private fun text(out: OutputStream, code: Int, s: String) = send(out, code, "text/plain; charset=utf-8", s.toByteArray())
    private fun html(out: OutputStream, code: Int, s: String) = send(out, code, "text/html; charset=utf-8", s.toByteArray(), extra = "Cache-Control: no-store\r\n")
    private fun redirect(out: OutputStream, to: String, cookie: String) {
        out.write("HTTP/1.1 302 Found\r\nLocation: $to\r\nSet-Cookie: $cookie\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush()
    }

    private val style = """<meta name="viewport" content="width=device-width,initial-scale=1"><style>
        :root{color-scheme:light dark;--a:#e8604c}body{font-family:system-ui,sans-serif;margin:0;background:Canvas;color:CanvasText}
        header{position:sticky;top:0;background:Canvas;padding:12px 20px;border-bottom:1px solid #8884;display:flex;gap:10px;flex-wrap:wrap;align-items:center;z-index:2}
        h1{font-size:20px;margin:0 12px 0 0}button,select{font:inherit;padding:7px 12px;border-radius:8px;border:1px solid #8886;background:Canvas;color:CanvasText;cursor:pointer}
        button.p{background:var(--a);color:#fff;border-color:var(--a)}#grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:6px;padding:12px 20px}
        .t{position:relative;aspect-ratio:1;background:#8882;border-radius:8px;overflow:hidden;cursor:pointer}.t img{width:100%;height:100%;object-fit:cover}
        .t.s{outline:4px solid var(--a);outline-offset:-4px}.t .v{position:absolute;bottom:4px;right:6px;color:#fff;text-shadow:0 0 3px #000;font-size:13px}
        #drop{margin:12px 20px;padding:18px;border:2px dashed #8888;border-radius:12px;text-align:center}#drop.o{border-color:var(--a)}
        .m{color:#888;font-size:14px}h2{font-size:15px;margin:18px 20px 0}form.l{max-width:360px;margin:80px auto;padding:20px;text-align:center}
        input{font:inherit;font-size:28px;letter-spacing:6px;text-align:center;width:200px;padding:8px;border-radius:8px;border:1px solid #8888}</style>"""

    private fun loginPage(error: String?) = """<!doctype html><html lang="fr"><head><meta charset="utf-8"><title>Pellicule</title>$style</head><body>
        <form class="l" method="post" action="/login"><h1>Pellicule</h1><p>Tape le code affiché sur le téléphone (écran « Partage Wi-Fi »).</p>
        <input name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="6" autofocus required><p><button class="p">Ouvrir</button></p>
        ${error?.let { "<p style='color:#d33'>$it</p>" } ?: ""}</form></body></html>"""

    private fun appPage() = """<!doctype html><html lang="fr"><head><meta charset="utf-8"><title>Pellicule — photos du téléphone</title>$style</head><body>
<header><h1>Pellicule</h1>
<select id="album"><option value="">Tous les albums</option></select>
<button class="p" id="new">Télécharger les nouvelles</button>
<button id="sel" disabled>Télécharger la sélection</button>
<button id="all">Tout télécharger</button>
<span class="m" id="info"></span></header>
<div id="drop">Glisse ici des photos ou vidéos de l'ordinateur pour les envoyer sur le téléphone (album « Pellicule »)<br>
<input type="file" id="pick" multiple accept="image/*,video/*" style="font-size:14px;width:auto;letter-spacing:0;border:0"></div>
<div class="m" style="margin:0 20px" id="last"></div>
<div id="grid"></div>
<form id="zf" method="post" action="/zip" style="display:none"><input name="ids"><input name="name"></form>
<script>
let items=[],sel=new Set();const g=document.getElementById('grid'),info=document.getElementById('info');
const LAST='pellicule-derniere-sauvegarde';
function fmt(n){return n>1e9?(n/1e9).toFixed(1)+' Go':(n/1e6).toFixed(0)+' Mo'}
function shown(){const a=document.getElementById('album').value;return items.filter(m=>!a||m.album===a)}
function render(){g.innerHTML='';const list=shown();const io=new IntersectionObserver(es=>es.forEach(e=>{if(e.isIntersecting){const i=e.target.querySelector('img');i.src=i.dataset.s;io.unobserve(e.target)}}),{rootMargin:'400px'});
 for(const m of list){const d=document.createElement('div');d.className='t'+(sel.has(m.id)?' s':'');d.title=m.name+' · '+new Date(m.date).toLocaleString('fr-FR');
  d.innerHTML='<img loading="lazy" data-s="/thumb/'+m.id+'">'+(m.video?'<span class="v">▶</span>':'');
  d.onclick=()=>{sel.has(m.id)?sel.delete(m.id):sel.add(m.id);d.classList.toggle('s');upd()};d.ondblclick=()=>{location.href='/file/'+m.id};g.appendChild(d);io.observe(d)}
 upd()}
function upd(){const l=shown();info.textContent=l.length+' éléments · '+fmt(l.reduce((s,m)=>s+m.size,0))+(sel.size?' · '+sel.size+' sélectionnés':'');
 document.getElementById('sel').disabled=!sel.size;const last=+localStorage.getItem(LAST)||0;const nw=items.filter(m=>m.added>last);
 document.getElementById('new').textContent='Télécharger les nouvelles ('+nw.length+')';document.getElementById('new').disabled=!nw.length;
 document.getElementById('last').textContent=last?'Dernière sauvegarde depuis ce navigateur : '+new Date(last).toLocaleString('fr-FR'):'Aucune sauvegarde depuis ce navigateur pour l\'instant : « nouvelles » = tout.'}
function zip(list,name){if(!list.length)return;const f=document.getElementById('zf');f.ids.value=list.map(m=>m.id).join(',');f.name.value=name;f.submit()}
document.getElementById('sel').onclick=()=>zip(items.filter(m=>sel.has(m.id)),'Pellicule-selection');
document.getElementById('all').onclick=()=>zip(shown(),'Pellicule-'+(document.getElementById('album').value||'tout'));
document.getElementById('new').onclick=()=>{const last=+localStorage.getItem(LAST)||0;const nw=items.filter(m=>m.added>last);zip(nw,'Pellicule-nouvelles');
 localStorage.setItem(LAST,Math.max(...nw.map(m=>m.added)));setTimeout(upd,500)};
document.getElementById('album').onchange=render;
async function load(){const r=await fetch('/api/media');if(r.status==401){location.reload();return}items=(await r.json()).sort((a,b)=>b.date-a.date);
 const al=[...new Set(items.map(m=>m.album))].sort();const s=document.getElementById('album');const cur=s.value;s.innerHTML='<option value="">Tous les albums</option>'+al.map(a=>'<option>'+a.replace(/</g,'&lt;')+'</option>').join('');s.value=cur;render()}
async function send(files){let ok=0;for(const f of files){info.textContent='Envoi de '+f.name+'…';const r=await fetch('/upload?name='+encodeURIComponent(f.name),{method:'PUT',body:f});if(r.ok)ok++;else info.textContent=f.name+' : '+await r.text()}
 info.textContent=ok+' fichier(s) envoyé(s) sur le téléphone';setTimeout(load,1500)}
const dr=document.getElementById('drop');dr.ondragover=e=>{e.preventDefault();dr.classList.add('o')};dr.ondragleave=()=>dr.classList.remove('o');
dr.ondrop=e=>{e.preventDefault();dr.classList.remove('o');send([...e.dataTransfer.files])};document.getElementById('pick').onchange=e=>send([...e.target.files]);
load();
</script></body></html>"""
}
