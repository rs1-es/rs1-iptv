package es.rs1.iptv

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Minimal logo loader: memory and disk cache, and downscaling to the size of the view. */
class LogoLoader(context: Context) {
    private val app = context.applicationContext
    private val folder = File(app.cacheDir, "logos")
    private val targetPx = (64 * app.resources.displayMetrics.density).toInt()

    private val memory: LruCache<String, Bitmap>
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())

    // Last request, first served: it is the one on screen.
    private val queue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable): Boolean = offerFirst(e)
    }
    private val pool = ThreadPoolExecutor(3, 3, 15, TimeUnit.SECONDS, queue).apply { allowCoreThreadTimeOut(true) }

    init {
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val limit = manager.memoryClass * 1024 * 1024 / 12
        memory = object : LruCache<String, Bitmap>(limit) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        pool.execute { trimDisk() }
    }

    /** Shows the logo in [view] and reports it with [onShown]; if it is not possible, the view stays empty. */
    fun load(url: String, view: ImageView, onShown: () -> Unit) {
        view.tag = url
        view.setImageDrawable(null)
        if (!url.startsWith("http", ignoreCase = true) || url in failed) return
        memory.get(url)?.let {
            view.setImageBitmap(it)
            onShown()
            return
        }
        pool.execute {
            if (view.tag != url) return@execute // the row already shows another channel
            val bitmap = fetchToMemory(url) ?: return@execute
            Repo.main.post {
                if (view.tag == url) {
                    view.setImageBitmap(bitmap)
                    onShown()
                }
            }
        }
    }

    /**
     * Logo for the widget, which has no view to fill in later. If it is not on the device yet, returns
     * null, downloads it and then calls [onReady] from another thread. Not for the main thread.
     */
    fun cached(url: String, onReady: () -> Unit): Bitmap? {
        if (!url.startsWith("http", ignoreCase = true) || url in failed) return null
        memory.get(url)?.let { return it }
        if (File(folder, sha1(url)).exists()) return fetchToMemory(url)
        if (pending.add(url)) pool.execute {
            val found = fetchToMemory(url) != null
            pending -= url
            if (found) onReady()
        }
        return null
    }

    private fun fetchToMemory(url: String): Bitmap? {
        val bitmap = fetch(url)
        if (bitmap == null) failed += url else memory.put(url, bitmap)
        return bitmap
    }

    /** Retries the logos that failed, for example after recovering the connection. */
    fun retryFailed() = failed.clear()

    private fun fetch(url: String): Bitmap? = try {
        val file = File(folder, sha1(url))
        if (!file.exists()) download(url, file)
        decode(file)
    } catch (_: IOException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: ClassCastException) {
        null
    }

    private fun download(url: String, file: File) {
        folder.mkdirs()
        Tls.install(app)
        val connection = URL(url).openConnection() as HttpURLConnection
        val temp = File.createTempFile("logo", null, folder)
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", Repo.USER_AGENT)
            if (connection.responseCode != 200) throw IOException()
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_LOGO_BYTES) throw IOException()
                        output.write(buffer, 0, read)
                    }
                }
            }
            temp.renameTo(file)
        } finally {
            temp.delete()
            connection.disconnect()
        }
    }

    private fun decode(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= targetPx) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return BitmapFactory.decodeFile(file.path, options)
    }

    private fun trimDisk() {
        val files = folder.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        for (file in files.sortedBy { it.lastModified() }) {
            total -= file.length()
            file.delete()
            if (total <= MAX_DISK_BYTES / 2) return
        }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_LOGO_BYTES = 3 * 1024 * 1024
        const val MAX_DISK_BYTES = 24L * 1024 * 1024
    }
}
