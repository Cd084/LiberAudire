package ca.liberaudire.art

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import ca.liberaudire.App
import ca.liberaudire.BuildConfig
import ca.liberaudire.Graph
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Book covers saved on the phone, so the car, the lock screen and the app show
 * them straight away on every start, on any network or none.
 *
 * Covers are handed out as content://…art/<hash>/<size> addresses that don't
 * depend on which server address is in use. The first time one is asked for
 * it's fetched from Plex and saved; after that it comes from the phone. A
 * changed cover in Plex has a new thumb path, so it gets a new address.
 */
class ArtCache(private val g: Graph) {
    private val dir = File(g.context.cacheDir, "art").apply { mkdirs() }
    private val noted = ConcurrentHashMap.newKeySet<String>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val http = g.http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    /** The address to show a cover at, or null if the book has none. */
    fun uri(thumb: String?, size: Int): Uri? {
        if (thumb.isNullOrEmpty()) return null
        val h = hash(thumb)
        if (noted.add(h)) {
            // Remember which Plex image this hash is, for fetching it later.
            val src = File(dir, "$h.src")
            if (!src.exists()) runCatching { src.writeText(thumb) }
        }
        return Uri.Builder().scheme("content").authority(AUTHORITY)
            .appendPath(h).appendPath(sizeFor(size).toString()).build()
    }

    /** The saved cover file, fetching it from Plex first if needed. Null if it can't. */
    fun file(h: String, size: Int): File? {
        val out = File(dir, "${h}_$size.img")
        if (out.length() > 0) return out.also { it.setLastModified(System.currentTimeMillis()) }
        val thumb = File(dir, "$h.src").takeIf { it.exists() }?.readText() ?: return null
        return synchronized(locks.getOrPut("${h}_$size") { Any() }) {
            if (out.length() > 0) return@synchronized out
            val s = g.server.value ?: return@synchronized null
            val base = s.baseUrl ?: runBlocking { withTimeoutOrNull(12_000) { s.connect() } }
            val url = base?.let { s.artUrl(thumb, size) } ?: return@synchronized null
            runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val tmp = File(dir, "${h}_$size.tmp")
                    tmp.outputStream().use { resp.body.byteStream().copyTo(it) }
                    if (tmp.length() > 0 && tmp.renameTo(out)) out else null.also { tmp.delete() }
                }
            }.getOrNull()
        }
    }

    /** Keeps saved covers under [maxBytes], removing the least recently shown. */
    fun trim(maxBytes: Long = 150_000_000L) {
        val files = dir.listFiles { f -> f.name.endsWith(".img") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        val AUTHORITY = "${BuildConfig.APPLICATION_ID}.art"
        private val SIZES = listOf(200, 400, 600, 800)

        /** Rounds up to one of a few sizes, so the same cover isn't saved at many sizes. */
        fun sizeFor(size: Int) = SIZES.firstOrNull { it >= size } ?: SIZES.last()

        fun hash(thumb: String): String =
            MessageDigest.getInstance("SHA-1").digest(thumb.toByteArray()).joinToString("") { "%02x".format(it) }

        fun isValid(h: String, size: Int) = h.length == 40 && h.all { it in '0'..'9' || it in 'a'..'f' } && size in SIZES
    }
}

/**
 * Serves saved covers to Android Auto, the system media controls and the app.
 * Read-only, and only images this app has handed out an address for.
 */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Covers are read-only")
        val (h, sizeText) = uri.pathSegments.takeIf { it.size == 2 } ?: throw FileNotFoundException(uri.toString())
        val size = sizeText.toIntOrNull() ?: throw FileNotFoundException(uri.toString())
        if (!ArtCache.isValid(h, size)) throw FileNotFoundException(uri.toString())
        val f = App.graph(context!!).art.file(h, size) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
