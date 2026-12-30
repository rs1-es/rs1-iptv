package es.rs1.iptv

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.NumberFormat
import java.util.concurrent.Executors
import javax.net.ssl.SSLException

/** Text resolved when shown, because the app may use a different language from the device. */
typealias Text = (Context) -> String

/** Access to the data. It lives as long as the process, so an import outlives the screen. */
@SuppressLint("StaticFieldLeak") // It only holds the application context.
object Repo {
    interface Listener {
        /** The playlists or their channels have changed. */
        fun onDataChanged()

        /** An import or a backup has started or finished. */
        fun onTaskState()
    }

    /**
     * Name the app uses to identify itself to servers. It must not contain "IPTV": some of them, such
     * as those of RTVE and RAI, answer with a 403 error to any program carrying that word.
     */
    @OptIn(UnstableApi::class)
    val USER_AGENT = "RS1/${BuildConfig.VERSION_NAME} (Linux;Android ${Build.VERSION.RELEASE}) ${MediaLibraryInfo.VERSION_SLASHY}"

    private lateinit var context: Context
    lateinit var db: Db
        private set

    val main = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor()
    private val writer = Executors.newSingleThreadExecutor()

    /** Shared by both screens so as not to keep the logos twice. */
    val logos by lazy { LogoLoader(context) }

    /** Screen visible right now. */
    var listener: Listener? = null

    /** Description of the task in progress (import or backup), or null. There is only one at a time. */
    var task: Text? = null
        private set

    /** Result of the last task, still to be shown. */
    var message: Text? = null

    /** Channels that can be switched between from the player. */
    var queue: LongArray = LongArray(0)

    fun init(app: Context) {
        context = app
        db = Db(app)
        reader.execute { Tls.install(app) }
    }

    /** Runs [work] in the background and delivers the result on the main thread. */
    fun <T> load(work: (Db) -> T, done: (T) -> Unit) {
        reader.execute {
            val result = work(db)
            main.post { done(result) }
        }
    }

    fun setFavorite(id: Long, fav: Boolean, done: () -> Unit = {}) = write({ it.setFavorite(id, fav) }, done)

    fun setFavoriteOrder(ids: LongArray) = write({ it.setFavoriteOrder(ids) }) {}

    fun rename(id: Long, name: String) = write({ it.renamePlaylist(id, name) }) { listener?.onDataChanged() }

    fun delete(id: Long) = write({ it.deletePlaylist(id) }) { listener?.onDataChanged() }

    private fun write(work: (Db) -> Unit, done: () -> Unit) {
        writer.execute {
            work(db)
            main.post(done)
            refreshWidget()
        }
    }

    private val widget = Runnable { FavoritesWidget.refresh(context) }

    /** Shows the changes in the widget. Several in a row count as one. */
    fun refreshWidget(delay: Long = 300) {
        main.removeCallbacks(widget)
        main.postDelayed(widget, delay)
    }

    // --- Long tasks ---

    /** Returns false, and reports it, if another one is already running. */
    private fun begin(text: Text): Boolean {
        val free = task == null
        if (free) task = text else message = { it.getString(R.string.task_busy) }
        listener?.onTaskState()
        return free
    }

    private fun end(result: Text, changed: Boolean) {
        task = null
        message = result
        listener?.onTaskState()
        if (changed) {
            listener?.onDataChanged()
            refreshWidget()
        }
    }

    /** Fetches the file on its own thread, so as not to block the favorites, and then saves it. */
    private fun <T> fetchAndSave(fetch: (File) -> Unit, save: (File) -> T, done: (Result<T>) -> Unit) {
        Thread {
            val file = File(context.cacheDir, "import.tmp")
            val fetched = runCatching { fetch(file) }
            writer.execute {
                val result = fetched.mapCatching { save(file) }
                file.delete()
                main.post { done(result) }
            }
        }.start()
    }

    private fun copy(uri: Uri, target: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
        input.use { from -> target.outputStream().use { from.copyTo(it) } }
    }

    // --- Import ---

    fun importUrl(name: String, url: String) =
        import(null, name.ifEmpty { Uri.parse(url).host.orEmpty() }, url) { download(url, it) }

    fun importFile(name: String, uri: Uri) = import(null, name, null) { copy(uri, it) }

    fun refresh(playlist: Playlist) {
        val url = playlist.url ?: return
        import(playlist.id, playlist.name, url) { download(url, it) }
    }

    private fun import(id: Long?, name: String, url: String?, fetch: (File) -> Unit) {
        if (!begin { it.getString(R.string.importing, name) }) return
        fetchAndSave({
            Tls.install(context)
            fetch(it)
        }, { save(id, name, url, it) }) { result ->
            result.fold(
                { count -> end({ it.getString(R.string.import_done, name, channelCount(it, count)) }, true) },
                { error -> end({ it.getString(R.string.import_failed, name, describe(it, error)) }, false) },
            )
        }
    }

    private fun save(id: Long?, name: String, url: String?, file: File): Int =
        try {
            db.savePlaylist(id, name, url) { add -> M3uParser.parse(file, add) }
        } catch (e: M3uParser.SingleStreamException) {
            // The address points directly to a channel, not to a playlist.
            if (url == null) throw e
            db.savePlaylist(id, name, url) { add -> add(M3uEntry(name, url)) }
        }

    private fun describe(context: Context, error: Throwable): String = when (error) {
        is EmptyPlaylistException, is M3uParser.SingleStreamException -> context.getString(R.string.err_not_m3u)
        is HttpException -> context.getString(R.string.err_http, error.code)
        is UnknownHostException -> context.getString(R.string.err_host)
        is SocketTimeoutException -> context.getString(R.string.err_timeout)
        is SSLException -> context.getString(R.string.err_tls)
        else -> context.getString(R.string.err_generic)
    }

    // --- Backup ---

    fun exportBackup(uri: Uri) {
        if (!begin { it.getString(R.string.backup_exporting) }) return
        val preferences = Backup.Preferences(
            Settings.quality, Settings.subtitles, Settings.background,
            Settings.language, Settings.startInFavorites, Settings.theme
        )
        // On the writer thread, so that nothing changes halfway through the backup.
        writer.execute {
            val result = runCatching {
                val resolver = context.contentResolver
                // "wt" empties the file if it already existed; not all file managers support it.
                val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                    ?: resolver.openOutputStream(uri) ?: throw FileNotFoundException()
                out.use { Backup.write(it, db, preferences) }
            }
            main.post {
                end({ it.getString(if (result.isSuccess) R.string.backup_exported else R.string.backup_export_failed) }, false)
            }
        }
    }

    fun importBackup(uri: Uri) {
        if (!begin { it.getString(R.string.backup_importing) }) return
        fetchAndSave({ copy(uri, it) }, { Backup.read(it, db) }) { result ->
            val preferences = result.getOrNull()
            if (preferences == null) {
                end({ it.getString(R.string.backup_invalid) }, false)
            } else {
                Settings.quality = preferences.quality
                Settings.subtitles = preferences.subtitles
                Settings.background = preferences.background
                Settings.startInFavorites = preferences.startInFavorites
                val newTheme = preferences.theme != Settings.theme
                if (newTheme) Settings.theme = preferences.theme
                val newLanguage = preferences.language != Settings.language
                if (newLanguage) Settings.language = preferences.language
                // Changing the theme or the language recreates the screen: wait for it before showing the message.
                val delay = if (newTheme || newLanguage) 600L else 0L
                main.postDelayed({ end({ it.getString(R.string.backup_imported) }, true) }, delay)
            }
        }
    }

    // --- Download ---

    private fun download(url: String, target: File) {
        var current = URL(url)
        repeat(6) {
            val connection = current.openConnection() as? HttpURLConnection ?: throw IOException()
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.instanceFollowRedirects = false // it does not follow redirects between http and https
                connection.setRequestProperty("User-Agent", USER_AGENT)
                val code = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (code in 300..399 && location != null) {
                    current = URL(current, location)
                    return@repeat
                }
                if (code !in 200..299) throw HttpException(code)
                connection.inputStream.use { from -> target.outputStream().use { from.copyTo(it) } }
                return
            } finally {
                connection.disconnect()
            }
        }
        throw IOException()
    }

    private class HttpException(val code: Int) : IOException()
}

fun channelCount(context: Context, count: Int): String =
    context.resources.getQuantityString(R.plurals.channels, count, NumberFormat.getInstance(context.textLocale()).format(count))
