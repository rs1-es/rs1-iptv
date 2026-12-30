package es.rs1.iptv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.snackbar.Snackbar
import es.rs1.iptv.ChipAdapter.Chip
import es.rs1.iptv.databinding.ActivityMainBinding
import es.rs1.iptv.databinding.ItemSuggestionBinding
import es.rs1.iptv.databinding.SheetAddBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), Repo.Listener {
    private lateinit var ui: ActivityMainBinding
    private lateinit var channels: ChannelAdapter
    private lateinit var playlists: PlaylistAdapter
    private lateinit var chips: ChipAdapter
    private lateinit var settings: SettingsScreen

    private var tab = R.id.tab_channels

    /** Tab whose content is on screen; it lags behind [tab] while the new one loads. */
    private var shownTab = 0
    private var playlistId: Long? = null
    private var group: String? = null

    /** Discards the results of queries that no longer match what is shown. */
    private var request = 0
    private var sheet: BottomSheetDialog? = null
    private var pendingName = ""

    /** The file being picked is a backup and not a playlist. */
    private var pickingBackup = false
    private val search = Runnable { reload(toTop = true) }

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument(), ::onFile)
    private val getContent = registerForActivityResult(ActivityResultContracts.GetContent(), ::onFile)
    private val createDocument =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
            if (uri != null) Repo.exportBackup(uri)
        }

    /** Manual order of the favorites. */
    private val sorter = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(list: RecyclerView, holder: RecyclerView.ViewHolder) =
            if (!channels.sorting) 0
            else makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
            )

        override fun onMove(
            list: RecyclerView, holder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
        ): Boolean {
            channels.move(holder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(holder, state)
            holder?.itemView?.isActivated = true
        }

        override fun clearView(list: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(list, holder)
            holder.itemView.isActivated = false
            Repo.setFavoriteOrder(channels.ids)
        }
    })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) tab = if (opensFavorites(intent)) R.id.tab_favorites else homeTab()
        savedInstanceState?.let {
            tab = it.getInt("tab", tab)
            playlistId = it.getLong("playlist", -1).takeIf { id -> id >= 0 }
            group = it.getString("group")
            pendingName = it.getString("name", "")
            pickingBackup = it.getBoolean("backup")
        }
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        channels = ChannelAdapter(Repo.db, Repo.logos, ::play, ::toggleFavorite, ::showMoveMenu, sorter::startDrag)
        playlists = PlaylistAdapter(::showPlaylist, ::showPlaylistMenu)
        chips = ChipAdapter(::onChip)

        settings = SettingsScreen(this, ui.settingsBox, ::pickBackupTarget, ::pickBackup) {
            snack(getString(R.string.no_app))
        }
        sorter.attachToRecyclerView(ui.list)
        ui.sort.setOnClickListener { setSorting(!channels.sorting) }

        ui.list.layoutManager = GridLayoutManager(this, 1)
        ui.list.setHasFixedSize(true)
        (ui.list.itemAnimator as SimpleItemAnimator).supportsChangeAnimations = false
        ui.chips.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        ui.chips.adapter = chips
        ui.chips.itemAnimator = null

        ui.search.doAfterTextChanged {
            ui.searchClear.isVisible = !it.isNullOrEmpty()
            ui.search.removeCallbacks(search)
            ui.search.postDelayed(search, 200)
        }
        ui.search.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }
        ui.searchClear.setOnClickListener { ui.search.text.clear() }
        ui.fab.setOnClickListener { showAddSheet() }
        ui.emptyAdd.setOnClickListener { showAddSheet() }
        ui.emptyAll.setOnClickListener {
            playlistId = null
            group = null
            if (tab == R.id.tab_favorites) ui.nav.selectedItemId = R.id.tab_channels else reload(toTop = true)
        }

        ui.nav.selectedItemId = tab
        ui.nav.setOnItemSelectedListener {
            if (tab != it.itemId) {
                tab = it.itemId
                hideKeyboard()
                reload(toTop = true)
            }
            true
        }
        ui.nav.setOnItemReselectedListener {
            ui.list.scrollToPosition(0)
            ui.settings.scrollTo(0, 0)
        }

        // Back undoes the search and the filters first.
        onBackPressedDispatcher.addCallback(this) {
            when {
                channels.sorting -> setSorting(false)
                ui.searchBox.isVisible && ui.search.length() > 0 -> ui.search.text.clear()
                tab == R.id.tab_channels && (group != null || playlistId != null) -> {
                    group = null
                    playlistId = null
                    reload(toTop = true)
                }
                tab != homeTab() -> ui.nav.selectedItemId = homeTab()
                else -> finish()
            }
        }

        // Same behavior of system bars and keyboard on all Android versions.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, ui.root).apply {
            isAppearanceLightStatusBars = !isNight()
            isAppearanceLightNavigationBars = !isNight()
        }
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            ui.root.setPadding(bars.left, bars.top, bars.right, keyboard)
            ui.nav.updatePadding(bottom = bars.bottom)
            ui.nav.updateLayoutParams {
                height = if (isLow()) (56 * resources.displayMetrics.density).toInt() + bars.bottom
                else ViewGroup.LayoutParams.WRAP_CONTENT
            }
            ui.nav.isVisible = keyboard == 0
            WindowInsetsCompat.CONSUMED
        }
        applyOrientation(resources.configuration)
        FavoritesWidget.updateAll(this) // changing the language or the theme recreates this screen
    }

    /** Tab the app starts on, and the last one when going back. */
    private fun homeTab() = if (Settings.startInFavorites) R.id.tab_favorites else R.id.tab_channels

    private fun opensFavorites(intent: Intent) = intent.getBooleanExtra(EXTRA_FAVORITES, false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (opensFavorites(intent)) ui.nav.selectedItemId = R.id.tab_favorites
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putLong("playlist", playlistId ?: -1)
        outState.putString("group", group)
        outState.putString("name", pendingName)
        outState.putBoolean("backup", pickingBackup)
    }

    override fun onStart() {
        super.onStart()
        Repo.logos.retryFailed()
        Repo.refreshWidget() // it may be missing logos as well
        Repo.listener = this
        onTaskState()
        reload()
    }

    override fun onStop() {
        if (Repo.listener === this) Repo.listener = null
        super.onStop()
    }

    override fun onDestroy() {
        sheet?.dismiss()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig)
    }

    /** With little height, the bottom bar only keeps the icons. */
    private fun isLow() = resources.configuration.screenHeightDp < 480

    /** In landscape, title and search box share a row to leave more room for the channels. */
    private fun applyOrientation(config: Configuration) {
        val density = resources.displayMetrics.density
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wide = landscape || config.screenWidthDp >= 600
        ui.nav.labelVisibilityMode =
            if (isLow()) NavigationBarView.LABEL_VISIBILITY_UNLABELED else NavigationBarView.LABEL_VISIBILITY_LABELED
        ViewCompat.requestApplyInsets(ui.root) // recalculates the height of the bottom bar
        ui.header.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        ui.titleRow.updateLayoutParams {
            width = if (wide) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        }
        ui.searchBox.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (wide) 0 else LinearLayout.LayoutParams.MATCH_PARENT
            weight = if (wide) 1f else 0f
            topMargin = if (wide) 0 else (8 * density).toInt()
        }
        (ui.list.layoutManager as GridLayoutManager).spanCount = maxOf(1, config.screenWidthDp / 320)
    }

    // --- Content ---

    /**
     * Prepares the screen for the chosen tab. It is called once its content is ready, so that
     * everything changes at once and the new title is never seen above the previous channels.
     */
    private fun showTab(toTop: Boolean) {
        val changed = tab != shownTab
        shownTab = tab
        // The animation only helps when removing a favorite. With other content it would be a fade to black.
        if (changed || toTop || tab != R.id.tab_favorites) skipAnimation()
        if (changed) channels.sorting = false
        ui.title.setText(
            when (tab) {
                R.id.tab_favorites -> R.string.tab_favorites
                R.id.tab_playlists -> R.string.tab_playlists
                R.id.tab_settings -> R.string.tab_settings
                else -> R.string.tab_channels
            }
        )
        ui.searchBox.isVisible = (tab == R.id.tab_channels || tab == R.id.tab_favorites) && !channels.sorting
        ui.fab.isVisible = false
        ui.settings.isVisible = tab == R.id.tab_settings
        if (tab != R.id.tab_favorites) ui.sort.isVisible = false
        ui.sort.setText(if (channels.sorting) R.string.sort_done else R.string.sort)
    }

    /** The next change of the list will be shown instantly. */
    private fun skipAnimation() {
        val animator = ui.list.itemAnimator ?: return
        ui.list.itemAnimator = null
        // Runs after the list is laid out, which is already pending when its turn comes.
        ui.list.requestLayout()
        ui.list.post { ui.list.itemAnimator = animator }
    }

    private fun reload(toTop: Boolean = false) {
        ui.search.removeCallbacks(search)
        val current = ++request
        if (shownTab == 0) showTab(toTop) // when the app opens there is nothing previous to keep

        if (tab == R.id.tab_settings) {
            showTab(toTop)
            ui.chips.isVisible = false
            ui.empty.isVisible = false
            ui.list.isVisible = false
            ui.count.text = ""
            settings.refresh()
            return
        }

        if (tab == R.id.tab_playlists) {
            Repo.load({ it.playlists() }) { items ->
                if (current != request) return@load
                showTab(toTop)
                ui.chips.isVisible = false
                ui.count.text = ""
                playlists.submit(items)
                if (ui.list.adapter !== playlists) ui.list.adapter = playlists
                ui.fab.isVisible = items.isNotEmpty()
                showEmpty(items.isEmpty(), R.drawable.ic_list, R.string.empty_start_title, R.string.empty_start_text, true)
            }
            return
        }

        val favorites = tab == R.id.tab_favorites
        val query = ui.search.text.toString().trim()
        Repo.load({ db ->
            val lists = db.playlists()
            // The chosen playlist or category may be gone.
            val list = lists.find { it.id == playlistId }
            val groups = if (favorites) emptyList() else db.groups(list?.id)
            val shownGroup = group?.takeIf { it in groups }
            val filter =
                if (favorites) Filter(query = query, favOnly = true)
                else Filter(list?.id, shownGroup, query)
            Content(list, groups, shownGroup, db.channelIds(filter), lists.isEmpty())
        }) { content ->
            if (current != request) return@load
            showTab(toTop)
            if (!favorites) {
                playlistId = content.playlist?.id
                group = content.group
                showChips(content)
            } else {
                ui.chips.isVisible = false
                ui.sort.isVisible = channels.sorting || query.isEmpty() && content.ids.size > 1
            }
            channels.submit(content.ids)
            if (ui.list.adapter !== channels) ui.list.adapter = channels
            if (toTop) ui.list.scrollToPosition(0)
            ui.count.text = if (content.ids.isEmpty()) "" else channelCount(this, content.ids.size)

            val empty = content.ids.isEmpty()
            val filtered = favorites || content.playlist != null || content.group != null
            when {
                content.noPlaylists ->
                    showEmpty(empty, R.drawable.ic_tv, R.string.empty_start_title, R.string.empty_start_text, true)
                favorites && query.isEmpty() ->
                    showEmpty(empty, R.drawable.ic_heart_outline, R.string.empty_fav_title, R.string.empty_fav_text)
                else ->
                    showEmpty(
                        empty, R.drawable.ic_search, R.string.empty_search_title,
                        R.string.empty_search_text, canWiden = filtered
                    )
            }
        }
    }

    private class Content(
        val playlist: Playlist?,
        val groups: List<String>,
        val group: String?,
        val ids: LongArray,
        val noPlaylists: Boolean,
    )

    private fun showChips(content: Content) {
        val items = ArrayList<Chip>()
        content.playlist?.let { items += Chip.OnlyPlaylist(it.name) }
        if (content.groups.size > 1 || content.playlist != null) items += Chip.All
        if (content.groups.size > 1) content.groups.mapTo(items) { Chip.Group(it) }
        ui.chips.isVisible = items.isNotEmpty()
        chips.submit(items, content.group?.let { Chip.Group(it) } ?: Chip.All)
    }

    private fun showEmpty(
        show: Boolean, icon: Int, title: Int, text: Int, canAdd: Boolean = false, canWiden: Boolean = false,
    ) {
        ui.empty.isVisible = show
        ui.list.isVisible = !show
        if (!show) return
        ui.emptyIcon.setImageResource(icon)
        ui.emptyTitle.setText(title)
        ui.emptyText.setText(text)
        ui.emptyAdd.isVisible = canAdd
        ui.emptyAll.isVisible = canWiden
    }

    private fun onChip(chip: Chip) {
        when (chip) {
            is Chip.OnlyPlaylist -> {
                playlistId = null
                group = null
            }
            is Chip.All -> group = null
            is Chip.Group -> group = chip.name
        }
        reload(toTop = true)
    }

    private fun play(channel: Channel) {
        hideKeyboard()
        Repo.queue = channels.ids
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_ID, channel.id))
    }

    private fun toggleFavorite(channel: Channel) {
        val changed = channel.copy(fav = !channel.fav)
        channels.update(changed)
        Repo.setFavorite(changed.id, changed.fav) {
            if (tab == R.id.tab_favorites) reload() else channels.update(changed)
        }
    }

    // --- Order of the favorites ---

    private fun setSorting(sorting: Boolean) {
        hideKeyboard()
        channels.sorting = sorting
        ui.sort.setText(if (sorting) R.string.sort_done else R.string.sort)
        ui.searchBox.isVisible = !sorting
        ui.sort.isVisible = sorting || channels.itemCount > 1
    }

    /** Alternative to dragging: for long lists, remote controls and screen readers. */
    private fun showMoveMenu(holder: ChannelAdapter.Holder) {
        PopupMenu(this, holder.ui.drag).apply {
            val last = channels.itemCount - 1
            val from = holder.bindingAdapterPosition
            fun option(title: Int, target: (Int) -> Int) {
                if (from !in 0..last || target(from) !in 0..last || target(from) == from) return
                menu.add(title).setOnMenuItemClickListener {
                    // The list may have changed with the menu open.
                    val position = holder.bindingAdapterPosition
                    if (position in channels.ids.indices && target(position) in channels.ids.indices) {
                        channels.move(position, target(position))
                        ui.list.scrollToPosition(target(position))
                        Repo.setFavoriteOrder(channels.ids)
                    }
                    true
                }
            }
            option(R.string.sort_first) { 0 }
            option(R.string.sort_up) { it - 1 }
            option(R.string.sort_down) { it + 1 }
            option(R.string.sort_last) { last }
            show()
        }
    }

    // --- Playlists ---

    private fun showPlaylist(playlist: Playlist) {
        playlistId = playlist.id
        group = null
        ui.search.text.clear()
        ui.nav.selectedItemId = R.id.tab_channels
    }

    private fun showPlaylistMenu(playlist: Playlist, anchor: View) {
        PopupMenu(this, anchor).apply {
            if (playlist.url != null) menu.add(Menu.NONE, 1, 1, R.string.action_refresh)
            menu.add(Menu.NONE, 2, 2, R.string.action_rename)
            menu.add(Menu.NONE, 3, 3, R.string.action_delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> Repo.refresh(playlist)
                    2 -> showRename(playlist)
                    3 -> showDelete(playlist)
                }
                true
            }
            show()
        }
    }

    private fun showRename(playlist: Playlist) {
        val field = EditText(this).apply {
            setText(playlist.name)
            setSelection(length())
            maxLines = 1
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val margin = (24 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(margin, margin / 3, margin, 0)
            addView(field)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.action_rename)
            .setView(box)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val name = field.text.toString().trim()
                if (name.isNotEmpty()) Repo.rename(playlist.id, name)
            }
            .show()
    }

    private fun showDelete(playlist: Playlist) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_title, playlist.name))
            .setMessage(R.string.delete_text)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ -> Repo.delete(playlist.id) }
            .show()
    }

    private fun showAddSheet() {
        val form = SheetAddBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(form.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        fun submit() {
            val url = normalizeUrl(form.url.text.toString())
            if (url == null) {
                form.urlLayout.error = getString(R.string.url_invalid)
                form.url.requestFocus()
                return
            }
            hideKeyboard(form.root)
            Repo.importUrl(form.name.text.toString().trim(), url)
            dialog.dismiss()
        }
        form.url.doAfterTextChanged { form.urlLayout.error = null }
        form.url.setOnEditorActionListener { _, _, _ ->
            submit()
            true
        }
        form.addUrl.setOnClickListener { submit() }
        form.addFile.setOnClickListener {
            hideKeyboard(form.root)
            pendingName = form.name.text.toString().trim()
            dialog.dismiss()
            pickFile(backup = false)
        }
        Repo.load({ db -> db.playlists().mapNotNull { it.url } }) { added ->
            for (suggestion in SUGGESTIONS) {
                val row = ItemSuggestionBinding.inflate(layoutInflater, form.suggestions, true)
                row.title.text = suggestion.name
                if (suggestion.url in added) {
                    row.detail.setText(R.string.suggestion_added)
                    row.icon.setImageResource(R.drawable.ic_check)
                    row.root.isFocusable = false
                } else {
                    row.detail.setText(suggestion.text)
                    row.root.setOnClickListener {
                        hideKeyboard(form.root)
                        Repo.importUrl(form.name.text.toString().trim().ifEmpty { suggestion.name }, suggestion.url)
                        dialog.dismiss()
                    }
                }
            }
        }
        // On old Android versions the keyboard would open by itself and cover the recommended playlists.
        dialog.window?.run {
            val adjust = attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            setSoftInputMode(adjust or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        }
        dialog.setOnDismissListener { sheet = null }
        sheet = dialog
        dialog.show()
    }

    /** Adds http:// if missing. Returns null if it does not look like a web address. */
    private fun normalizeUrl(text: String): String? {
        val typed = text.trim()
        val url = if (typed.contains("://")) typed else "http://$typed"
        val uri = Uri.parse(url)
        val valid = uri.scheme?.lowercase() in listOf("http", "https") &&
            !uri.host.isNullOrEmpty() && url.none { it.isWhitespace() }
        return if (valid) url else null
    }

    private fun pickFile(backup: Boolean) {
        pickingBackup = backup
        // Not filtered by type: each file manager labels .m3u files in its own way.
        try {
            openDocument.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            try {
                getContent.launch("*/*")
            } catch (_: ActivityNotFoundException) {
                snack(getString(R.string.no_file_picker))
            }
        }
    }

    private fun onFile(uri: Uri?) {
        if (uri == null) return
        if (pickingBackup) return confirmBackup(uri)
        val fileName = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        val name = pendingName.ifEmpty { fileName?.substringBeforeLast('.').orEmpty() }
            .ifEmpty { getString(R.string.default_playlist) }
        Repo.importFile(name, uri)
        pendingName = ""
    }

    // --- Backup ---

    private fun pickBackupTarget() {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
        try {
            createDocument.launch("RS1-IPTV-$date.json.gz")
        } catch (_: ActivityNotFoundException) {
            snack(getString(R.string.no_file_picker))
        }
    }

    private fun pickBackup() = pickFile(backup = true)

    private fun confirmBackup(uri: Uri) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_import)
            .setMessage(R.string.backup_import_confirm)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.backup_replace) { _, _ -> Repo.importBackup(uri) }
            .show()
    }

    // --- Repo.Listener ---

    override fun onDataChanged() = reload()

    override fun onTaskState() {
        val task = Repo.task
        ui.progress.isVisible = task != null
        ui.progressText.isVisible = task != null
        if (task != null) ui.progressText.text = task(this)
        Repo.message?.let {
            snack(it(this))
            Repo.message = null
        }
    }

    private fun snack(text: String) {
        Snackbar.make(ui.content, text, Snackbar.LENGTH_LONG).setTextMaxLines(4).show()
    }

    private fun hideKeyboard() {
        ui.search.clearFocus()
        hideKeyboard(ui.search)
    }

    private fun hideKeyboard(view: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(view.windowToken, 0)
    }

    companion object {
        /** Open on the favorites, whatever the start tab is. */
        const val EXTRA_FAVORITES = "favorites"
    }
}
