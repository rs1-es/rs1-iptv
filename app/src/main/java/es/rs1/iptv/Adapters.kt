package es.rs1.iptv

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.util.LruCache
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import es.rs1.iptv.databinding.ItemChannelBinding
import es.rs1.iptv.databinding.ItemPlaylistBinding
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

/** Keeps only the ids and reads the channels in pages while scrolling. */
class ChannelAdapter(
    private val db: Db,
    private val logos: LogoLoader,
    private val onClick: (Channel) -> Unit,
    private val onFavorite: (Channel) -> Unit,
    /** The handle of a channel has been tapped while sorting. */
    private val onHandle: (Holder) -> Unit = {},
    /** A drag by the handle has started. */
    private val onDrag: (Holder) -> Unit = {},
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

    class Holder(val ui: ItemChannelBinding) : RecyclerView.ViewHolder(ui.root) {
        var channel: Channel? = null
    }

    var ids = LongArray(0)
        private set
    private val cache = LruCache<Long, Channel>(8 * PAGE)

    /** While sorting, each row has a handle instead of the heart. */
    var sorting = false
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    /** Channel being watched, which is highlighted. */
    var currentId = 0L
        set(value) {
            val old = field
            if (old == value) return
            field = value
            for (id in longArrayOf(old, value)) {
                val index = ids.indexOf(id)
                if (index >= 0) notifyItemChanged(index)
            }
        }

    init {
        setHasStableIds(true)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(newIds: LongArray) {
        ids = newIds
        cache.evictAll()
        notifyDataSetChanged()
    }

    /** Shows whether a channel is a favorite, also in its copies. */
    fun update(channel: Channel) {
        val copies = cache.snapshot().values.filter { it.url == channel.url && it.id != channel.id }
        for (changed in copies.map { it.copy(fav = channel.fav) } + channel) {
            cache.put(changed.id, changed)
            val index = ids.indexOf(changed.id)
            if (index >= 0) notifyItemChanged(index, changed)
        }
    }

    fun move(from: Int, to: Int) {
        val order = ids.toMutableList()
        order.add(to, order.removeAt(from))
        ids = order.toLongArray()
        notifyItemMoved(from, to)
    }

    private fun channelAt(position: Int): Channel? {
        cache.get(ids[position])?.let { return it }
        val from = position / PAGE * PAGE
        val page = db.channels(ids.slice(from until minOf(from + PAGE, ids.size)))
        page.forEach { (id, channel) -> cache.put(id, channel) }
        return page[ids[position]]
    }

    override fun getItemCount() = ids.size
    override fun getItemId(position: Int) = ids[position]

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        holder.itemView.setOnClickListener { if (sorting) onHandle(holder) else holder.channel?.let(onClick) }
        holder.ui.drag.setOnClickListener { onHandle(holder) }
        dragFromHandle(holder)
        holder.ui.fav.setOnClickListener { holder.channel?.let(onFavorite) }
        return holder
    }

    /** Tapping the handle opens the menu; sliding the finger, even slightly, starts the drag. */
    @SuppressLint("ClickableViewAccessibility") // the touch still reaches the OnClickListener
    private fun dragFromHandle(holder: Holder) {
        val slop = ViewConfiguration.get(holder.itemView.context).scaledTouchSlop / 2
        var startY = 0f
        holder.ui.drag.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startY = event.rawY
                MotionEvent.ACTION_MOVE -> if (abs(event.rawY - startY) > slop) onDrag(holder)
            }
            false
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        val changed = payloads.lastOrNull() as? Channel
        if (changed == null) {
            onBindViewHolder(holder, position)
        } else {
            holder.channel = changed
            showFavorite(holder.ui.fav, changed.fav)
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val channel = channelAt(position)
        val ui = holder.ui
        holder.channel = channel
        ui.root.isActivated = ids[position] == currentId
        ui.name.text = channel?.name
        ui.group.text = channel?.group
        ui.group.visibility = if (channel?.group.isNullOrEmpty()) View.GONE else View.VISIBLE
        ui.initials.text = initials(channel?.name.orEmpty())
        ui.initials.visibility = View.VISIBLE
        showFavorite(ui.fav, channel?.fav == true)
        ui.fav.visibility = if (sorting) View.GONE else View.VISIBLE
        ui.drag.visibility = if (sorting) View.VISIBLE else View.GONE
        logos.load(channel?.logo.orEmpty(), ui.logo) { ui.initials.visibility = View.INVISIBLE }
    }

    private companion object {
        const val PAGE = 50
    }
}

/** Shown in place of the logo. */
fun initials(name: String): String =
    name.split(' ', '-', '_', '|', ':')
        .mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() } }
        .take(2).joinToString("").uppercase()

fun showFavorite(
    button: ImageButton, fav: Boolean, idleColor: Int = R.color.text_dim, context: Context = button.context,
) {
    // The color goes first: Android 5 ignores the changes made after loading the icon.
    button.imageTintList = ColorStateList.valueOf(
        ContextCompat.getColor(context, if (fav) R.color.accent_light else idleColor)
    )
    button.setImageResource(if (fav) R.drawable.ic_heart else R.drawable.ic_heart_outline)
    button.contentDescription = context.getString(if (fav) R.string.favorite_remove else R.string.favorite_add)
}

class PlaylistAdapter(
    private val onClick: (Playlist) -> Unit,
    private val onMore: (Playlist, View) -> Unit,
) : RecyclerView.Adapter<PlaylistAdapter.Holder>() {

    class Holder(val ui: ItemPlaylistBinding) : RecyclerView.ViewHolder(ui.root)

    private var items = emptyList<Playlist>()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(newItems: List<Playlist>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        holder.ui.name.text = item.name
        // Only the server: the full address usually carries a username and password.
        val source = item.url?.let { android.net.Uri.parse(it).host.orEmpty() }
            ?: context.getString(R.string.playlist_file)
        holder.ui.detail.text = context.getString(
            R.string.playlist_detail,
            channelCount(context, item.count),
            updated(context, item.updatedAt),
            source,
        )
        holder.ui.icon.setImageResource(if (item.url == null) R.drawable.ic_file else R.drawable.ic_list)
        holder.itemView.setOnClickListener { onClick(item) }
        holder.ui.more.setOnClickListener { onMore(item, it) }
    }
}

/** The time if it was today; otherwise, the date. */
private fun updated(context: android.content.Context, time: Long): String {
    val locale = context.textLocale()
    val day = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
    val date = Date(time)
    return if (day.format(date) == day.format(Date())) DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(date)
    else day.format(date)
}

/** Row of categories. The first one may be the filter of a specific playlist. */
class ChipAdapter(private val onClick: (Chip) -> Unit) : RecyclerView.Adapter<ChipAdapter.Holder>() {

    sealed class Chip {
        data class OnlyPlaylist(val name: String) : Chip()
        /** Opens the list with all the categories. */
        data class Browse(val count: Int) : Chip()
        data object All : Chip()
        data class Group(val name: String) : Chip()
    }

    class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    private var items = emptyList<Chip>()
    private var selected: Chip = Chip.All

    @SuppressLint("NotifyDataSetChanged")
    fun submit(newItems: List<Chip>, newSelected: Chip) {
        if (items == newItems && selected == newSelected) return
        items = newItems
        selected = newSelected
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_chip, parent, false) as TextView)

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val chip = items[position]
        val context = holder.text.context
        holder.text.text = when (chip) {
            is Chip.OnlyPlaylist -> context.getString(R.string.playlist_filter, chip.name)
            is Chip.Browse -> "${context.getString(R.string.categories)} · ${chip.count}"
            is Chip.All -> context.getString(R.string.all)
            is Chip.Group -> categoryName(context, chip.name)
        }
        val icon = if (chip is Chip.Browse) R.drawable.ic_list else 0
        holder.text.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        holder.text.isActivated = chip == selected
        holder.text.isSelected = chip == selected // announced by screen readers
        holder.text.setOnClickListener { onClick(chip) }
    }
}
