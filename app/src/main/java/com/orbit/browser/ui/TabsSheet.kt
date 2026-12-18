package com.orbit.browser.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.browser.Tab
import com.orbit.browser.databinding.ItemTabViaBinding
import com.orbit.browser.util.UrlUtils

/**
 * Via 7.3.4 (gerçek cihaz) sekme sayfası: alt çubuk menüsünün üstünde açılan,
 * üst köşeleri 16dp yuvarlatılmış #FBFBFB sayfa.
 *
 * ```
 *  48dp  [24dp favicon]  başlık (etkin sekme #6F8DE1)             [✕ 48dp]
 *  48dp                          +
 *  ── alt çubuk (48dp) ──────────────────────────────────────────────────
 * ```
 *
 * Sayfa başına 8dp üst/alt boşluk; satır 48dp. "+" uzun basınca gizli sekme
 * açar, sağdaki taşma menüsü "tümünü kapat"ı sorar. Liste uzarsa kaydırılır.
 */
class TabsSheet(
    private val context: Context,
    /** Canlı sekme listesi ve geçerli sekme; kapatmadan sonra yeniden okunur. */
    private val tabs: () -> List<Tab>,
    private val current: () -> Tab?,
    private val onSelect: (Tab) -> Unit,
    private val onClose: (Tab) -> Unit,
    private val onNew: (incognito: Boolean) -> Unit,
    private val onCloseAll: () -> Unit
) {

    fun show() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Number) = (v.toFloat() * density + 0.5f).toInt()
        val metrics = context.resources.displayMetrics
        val maxRows = (((metrics.heightPixels * 0.5f) / density) / ROW_HEIGHT_DP).toInt().coerceAtLeast(1)

        val borderless = android.util.TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId

        val dialog = Dialog(context)

        // Dış kap tam ekran: üstte sayfayı karartan örtü, altta alt çubuğun
        // üstüne oturan sayfa. Pencere karartması kullanılmaz; böylece Via'daki
        // gibi alttaki 48dp araç çubuğu kararmadan beyaz kalır.
        // Alt çubuk alanı: Via'da sekme sayfası açıkken alt çubuktaki herhangi
        // bir düğüme (menü, ana sayfa, geri, sekme) dokunmak yalnızca sayfayı
        // kapatır, düğmenin kendi işlemini çalıştırmaz. Bu alan outer'ın alt
        // boşluğunda kaldığı için dokunuşu outer karşılar.
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener { dismiss(dialog) }
        }
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(0, 0, 0, dp(48) + nav)
            insets
        }
        val scrim = View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.orbit_scrim))
            setOnClickListener { dismiss(dialog) }
        }
        outer.addView(
            scrim,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_tabs_sheet)
            clipToOutline = true
            setPadding(0, dp(8), 0, dp(8))
        }
        val onSurface = MaterialColors.getColor(
            card, com.google.android.material.R.attr.colorOnSurface
        )

        fun heightFor(count: Int): Int =
            minOf(count, maxRows).coerceAtLeast(1) * dp(ROW_HEIGHT_DP)

        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val adapter = Adapter(
            items = ArrayList(tabs()),
            current = current(),
            onSelect = { tab ->
                onSelect(tab)
                dismiss(dialog)
            },
            onClose = { tab, position, self ->
                onClose(tab)
                val live = tabs()
                val oldCurrent = self.current
                self.current = current()
                if (position in self.items.indices && self.items[position] === tab) {
                    self.items.removeAt(position)
                } else {
                    self.items.clear()
                    self.items.addAll(live)
                }
                if (self.items == live) {
                    self.notifyItemRemoved(position)
                    if (oldCurrent !== self.current) {
                        val i = self.items.indexOf(self.current)
                        if (i >= 0) self.notifyItemChanged(i)
                    }
                } else {
                    self.items.clear()
                    self.items.addAll(live)
                    self.notifyDataSetChanged()
                }
                list.layoutParams = list.layoutParams.apply { height = heightFor(self.items.size) }
                list.requestLayout()
                if (self.items.isEmpty()) dismiss(dialog)
            }
        )
        list.adapter = adapter
        list.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, heightFor(adapter.itemCount)
        )
        card.addView(list)

        // Alt satır: ortada "+", sağda taşma (tümünü kapat). 48dp.
        val footer = FrameLayout(context)
        val add = ImageButton(context).apply {
            setImageResource(R.drawable.ic_via_plus)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(onSurface))
            setBackgroundResource(borderless)
            contentDescription = context.getString(R.string.new_tab)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener {
                onNew(false)
                dismiss(dialog)
            }
            setOnLongClickListener {
                onNew(true)
                dismiss(dialog)
                true
            }
        }
        footer.addView(add, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        val more = ImageButton(context).apply {
            setImageResource(R.drawable.ic_more)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(onSurface))
            setBackgroundResource(borderless)
            alpha = 0.6f
            contentDescription = context.getString(R.string.menu)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { b ->
                PopupMenu(context, b).apply {
                    menu.add(R.string.close_all_tabs)
                    setOnMenuItemClickListener {
                        confirmCloseAll { dismiss(dialog) }
                        true
                    }
                }.show()
            }
        }
        footer.addView(more, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        card.addView(
            footer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        )
        outer.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        dialog.setContentView(outer)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.attributes = w.attributes.apply {
                gravity = Gravity.BOTTOM
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            WindowCompat.setDecorFitsSystemWindows(w, false)
        }
        dialog.show()
        // Yalnız kart alttan kayar; örtü sabit kalır.
        card.startAnimation(android.view.animation.AnimationUtils.loadAnimation(context, R.anim.sheet_in))
    }

    private fun dismiss(dialog: Dialog) {
        runCatching { dialog.dismiss() }
    }

    private fun confirmCloseAll(dismiss: () -> Unit) {
        val count = tabs().size
        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle(R.string.close_all_tabs)
            .setMessage(context.resources.getQuantityString(R.plurals.close_all_tabs_confirm, count, count))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.close_all_tabs_action) { _, _ ->
                onCloseAll()
                dismiss()
            }
            .show()
    }

    private class Adapter(
        val items: ArrayList<Tab>,
        var current: Tab?,
        val onSelect: (Tab) -> Unit,
        val onClose: (Tab, Int, Adapter) -> Unit
    ) : RecyclerView.Adapter<Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTabViaBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val tab = items[position]
            bindIcon(holder, tab)
            val ctx = holder.itemView.context
            holder.binding.tabTitle.text = if (tab.isHome) {
                ctx.getString(R.string.home)
            } else {
                UrlUtils.titleOrHost(tab.title, tab.displayUrl())
            }
            val isActive = tab === current
            val activeColor = ContextCompat.getColor(ctx, R.color.orbit_tab_active)
            val normal = MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface)
            holder.binding.tabTitle.setTextColor(if (isActive) activeColor else normal)

            holder.itemView.setOnClickListener { onSelect(tab) }
            holder.binding.tabClose.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) onClose(items[index], index, this)
            }
        }

        override fun getItemCount() = items.size

        /** Sekme şeridiyle aynı kaynaklar: canlı sayfanın ikonu, sonra [FaviconStore]. */
        private fun bindIcon(holder: Holder, tab: Tab) {
            val icon = holder.binding.tabIcon
            val ctx = icon.context
            val host = UrlUtils.host(tab.displayUrl())
            holder.iconHost = host
            fun placeholder(res: Int) {
                ImageViewCompat.setImageTintList(
                    icon, ColorStateList.valueOf(
                        MaterialColors.getColor(icon, com.google.android.material.R.attr.colorOnSurface)
                    )
                )
                icon.setImageResource(res)
            }
            fun favicon(b: Bitmap) {
                ImageViewCompat.setImageTintList(icon, null)
                icon.setImageBitmap(b)
            }
            when {
                tab.incognito -> placeholder(R.drawable.ic_incognito)
                tab.isHome -> placeholder(R.drawable.ic_via_globe)
                host.isEmpty() -> placeholder(R.drawable.ic_via_globe)
                else -> {
                    val live = tab.webView?.favicon ?: FaviconStore.cached(host)
                    if (live != null) {
                        favicon(live)
                    } else {
                        placeholder(R.drawable.ic_via_globe)
                        val px = (24 * ctx.resources.displayMetrics.density).toInt()
                        FaviconStore.iconAsync(ctx, host, px) { bitmap ->
                            // Görünüm bu arada başka sekmeye bağlandıysa atılır.
                            if (bitmap != null && holder.iconHost == host) favicon(bitmap)
                        }
                    }
                }
            }
        }
    }

    private class Holder(val binding: ItemTabViaBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconHost: String = ""
    }

    private companion object {
        const val ROW_HEIGHT_DP = 48
    }
}
