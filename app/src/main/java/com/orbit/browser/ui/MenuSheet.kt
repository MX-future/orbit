package com.orbit.browser.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R

/**
 * Via 7.3.4 (gerçek cihaz) alt menü sayfası:
 *
 * ```
 * ┌──────────────────────────────────────┐  üst köşe 20dp, tam genişlik
 * │  ▢  ▢  ▢  ▢  ▢   (5 sütun × 72dp)    │  hücre 84dp: ikon 24dp (14dp üst) +
 * │  ▢  ▢  ▢  ▢  ▢   (10 öğe / sayfa)    │  etiket 11sp (10dp alt boşluk)
 * │              · · ·                   │  sayfa noktaları 4dp, 8dp aralık
 * │                          ⏻   ⌄      │  72×48dp iki yuva sağa yaslı
 * └──────────────────────────────────────┘
 * ```
 *
 * Kartın zemini yüzey rengi; sayfa açılırken alttan kayar, arkası %20 karartılır.
 * [Item.keepOpen] olan öğeler (gece modu, yakınlaştırma) kartı kapatmaz.
 */
class MenuSheet(private val context: Context) {

    data class Item(
        val id: Int,
        val iconRes: Int,
        val label: String,
        val enabled: Boolean = true,
        val active: Boolean = false,
        /** Doluysa satır "Yakınlaştır  −  %100  +" denetimi olarak çizilir. */
        val zoom: Zoom? = null,
        /** Menü kapanmadan eylemi çalıştırır (yakınlaştırma, gece modu). */
        val keepOpen: Boolean = false,
        /** Gridde değil, alt satırda güç düğmesi olarak çizilir. */
        val topAction: Boolean = false
    )

    /**
     * Eski üst çubuk düzeni için geriye dönük uyum: alt çubukta geri/ileri
     * zaten görünür olduğundan Via menüsünde ek satır çizilmez.
     */
    class Nav(
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val onBack: () -> Unit,
        val onForward: () -> Unit,
        val canBookmark: Boolean,
        val bookmarked: Boolean,
        val onBookmark: () -> Unit,
        val canReload: Boolean,
        val onReload: () -> Unit
    )

    /** Eski yakınlaştırma denetimi veri sınıfı (geriye dönük uyum). */
    class Zoom(val percent: Int, val step: (Int) -> Int)

    @Suppress("UNUSED_PARAMETER")
    fun show(items: List<Item>, nav: Nav? = null, onPick: (Int) -> Unit) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Number) = (v.toFloat() * density + 0.5f).toInt()

        val topActions = items.filter { it.topAction }
        val pages = items.filter { !it.topAction }.chunked(PAGE_SIZE).ifEmpty { listOf(emptyList()) }
        var page = 0

        val dialog = Dialog(context)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_menu_card)
            clipToOutline = true
            setPadding(0, dp(12), 0, 0)
        }
        val onSurface = MaterialColors.getColor(
            card, com.google.android.material.R.attr.colorOnSurface
        )
        val primary = MaterialColors.getColor(
            card, androidx.appcompat.R.attr.colorPrimary
        )
        val borderless = TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId

        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(
            grid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        // Sayfa noktaları: 4dp daireler, merkezler arası 8dp (Via ölçümü).
        val dots = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val dotOn = ContextCompat.getColor(context, R.color.orbit_dot_on)
        val dotOff = ContextCompat.getColor(context, R.color.orbit_dot_off)

        fun dotDot(): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotOff)
        }

        var showPageRef: (Int) -> Unit = {}

        fun renderDots() {
            dots.removeAllViews()
            if (pages.size <= 1) return
            pages.indices.forEach { i ->
                val box = FrameLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(8), dp(8))
                    setOnClickListener { if (i != page) showPageRef(i) }
                }
                val dot = View(context).apply {
                    background = dotDot().apply { setColor(if (i == page) dotOn else dotOff) }
                }
                box.addView(dot, FrameLayout.LayoutParams(dp(4), dp(4), Gravity.CENTER))
                dots.addView(box)
            }
        }

        fun showPage(index: Int) {
            page = index
            grid.removeAllViews()
            val chunk = pages.getOrNull(index) ?: return
            var row: LinearLayout? = null
            chunk.forEachIndexed { i, item ->
                if (i % COLUMNS == 0) {
                    row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    grid.addView(
                        row,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(CELL_HEIGHT_DP)
                        )
                    )
                }
                val cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(14), dp(2), 0)
                    isClickable = true
                    isFocusable = true
                    // Dokunma efekti hücrenin tamamını değil ikon+etiketi kaplar.
                    setBackgroundResource(R.drawable.bg_menu_cell)
                    alpha = if (item.enabled) 1f else 0.35f
                    setOnClickListener {
                        if (!item.enabled) return@setOnClickListener
                        if (!item.keepOpen) dismiss(dialog)
                        onPick(item.id)
                    }
                }
                cell.addView(
                    ImageView(context).apply {
                        setImageResource(item.iconRes)
                        setColorFilter(if (item.active) primary else onSurface)
                        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                    }
                )
                cell.addView(
                    TextView(context).apply {
                        text = item.label
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        includeFontPadding = false
                        setTextColor(if (item.active) primary else onSurface)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(10) }
                    }
                )
                row!!.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            renderDots()
        }

        showPageRef = { showPage(it) }

        // Nokta satırı (yalnız 1'den fazla sayfa varsa görünür).
        card.addView(
            dots,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8))
        )

        // Alt satır: sağa yaslı 72×48dp iki yuva — güç (çıkış) ve toplama.
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        fun addBottomButton(res: Int, desc: String, action: () -> Unit) {
            val b = ImageButton(context).apply {
                setImageResource(res)
                setColorFilter(onSurface)
                contentDescription = desc
                setBackgroundResource(borderless)
                scaleType = ImageView.ScaleType.CENTER
                setOnClickListener { action() }
            }
            actions.addView(b, LinearLayout.LayoutParams(dp(SLOT_WIDTH_DP), dp(48)))
        }
        topActions.forEach { item ->
            addBottomButton(item.iconRes, item.label) {
                dismiss(dialog)
                onPick(item.id)
            }
        }
        addBottomButton(R.drawable.ic_via_collapse, context.getString(R.string.close_menu)) {
            dismiss(dialog)
        }
        card.addView(
            actions,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                topMargin = dp(2)
            }
        )
        // Gezinme çubuğu / klavye boşluğu kartın zeminine eklenir.
        ViewCompat.setOnApplyWindowInsetsListener(card) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(0, dp(12), 0, bottom)
            insets
        }

        showPage(0)

        dialog.setContentView(card)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.attributes = w.attributes.apply {
                gravity = Gravity.BOTTOM
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                dimAmount = 0.2f
            }
            w.setWindowAnimations(R.style.SheetAnimation)
            WindowCompat.setDecorFitsSystemWindows(w, false)
        }
        dialog.show()
    }

    private fun dismiss(dialog: Dialog) {
        runCatching { dialog.dismiss() }
    }

    private companion object {
        const val PAGE_SIZE = 10
        const val COLUMNS = 5
        const val CELL_HEIGHT_DP = 84
        const val SLOT_WIDTH_DP = 72
    }
}
