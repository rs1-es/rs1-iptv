package es.rs1.iptv

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import es.rs1.iptv.databinding.ItemChoiceBinding
import es.rs1.iptv.databinding.SheetPickerBinding
import java.text.Collator

/** Row of a [PickerSheet]. Those that are not [enabled] are only shown. */
class Choice(
    val id: String, val name: String, val detail: String = "", val checked: Boolean = false, val enabled: Boolean = true,
)

/** Sorts by name as expected in the language of the app: accents do not send a name to the end. */
fun List<Choice>.sortedByName(context: Context): List<Choice> {
    val collator = Collator.getInstance(context.textLocale())
    return sortedWith { a, b -> collator.compare(a.name, b.name) }
}

/** Long list to choose from, with a search: the categories and the countries. */
class PickerSheet(
    context: Context, title: Int, hint: Int, choices: List<Choice>, private val onChoose: (Choice) -> Unit,
) : BottomSheetDialog(context) {
    private val ui = SheetPickerBinding.inflate(LayoutInflater.from(context))

    init {
        val start = choices.indexOfFirst { it.checked && it.enabled }.coerceAtLeast(0)
        val rows = Rows(choices)
        ui.title.setText(title)
        ui.list.layoutManager = LinearLayoutManager(context)
        ui.list.adapter = rows
        ui.list.itemAnimator = null
        ui.list.scrollToPosition((start - 2).coerceAtLeast(0))
        // With a remote or keyboard, the focus starts on the chosen one and not on the search.
        ui.list.doOnLayout {
            if (!ui.list.isInTouchMode) ui.list.post {
                ui.list.findViewHolderForAdapterPosition(start)?.itemView?.requestFocus()
            }
        }
        if (choices.size > MANY) {
            // As tall as it can be, since otherwise it would shrink while typing.
            ui.root.minimumHeight = context.resources.displayMetrics.heightPixels
        } else {
            ui.searchBox.isVisible = false
        }
        ui.search.setHint(hint)
        ui.search.doAfterTextChanged { text ->
            val words = normalizeForSearch(text.toString()).split(' ').filter { it.isNotEmpty() }
            rows.submit(choices.filter { choice ->
                val name = normalizeForSearch(choice.name)
                words.all { it in name }
            })
            ui.list.scrollToPosition(0)
        }
        setContentView(ui.root)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
    }

    override fun dismiss() {
        // Android 5 would leave the keyboard open over the screen below.
        context.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(ui.root.windowToken, 0)
        super.dismiss()
    }

    private class Holder(val ui: ItemChoiceBinding) : RecyclerView.ViewHolder(ui.root)

    private inner class Rows(private var items: List<Choice>) : RecyclerView.Adapter<Holder>() {
        @SuppressLint("NotifyDataSetChanged")
        fun submit(newItems: List<Choice>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemChoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val icon = if (item.checked) R.drawable.ic_check else 0
            holder.ui.name.text = item.name
            holder.ui.name.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            holder.ui.detail.text = item.detail
            holder.itemView.isSelected = item.checked
            holder.itemView.setOnClickListener {
                dismiss()
                onChoose(item)
            }
            holder.itemView.isEnabled = item.enabled
        }
    }

    private companion object {
        /** From this number on it is worth searching. */
        const val MANY = 15
    }
}
