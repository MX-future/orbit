package com.orbit.browser.ui

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.media.VideoSniffer
import java.net.URLDecoder
import java.util.Locale

/**
 * Video indirme (MVP) alt sayfası: sayfada bulunan doğrudan video dosyalarını
 * listeler, seçilen dosya mevcut indirme yöneticisine verilir.
 *
 * Görünüm kodla kurulur: tek bir liste, ek layout dosyası gerekmez.
 */
class VideoDownloadSheet(
    private val context: Context,
    private val pageHost: String,
    private val candidates: List<VideoSniffer.Candidate>,
    private val onDownload: (VideoSniffer.Candidate) -> Unit
) {

    fun show() {
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(20))
        }

        val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = MaterialColors.getColor(root, androidx.appcompat.R.attr.colorPrimary)

        // Drag handle.
        root.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = dp(2)
                bottomMargin = dp(14)
            }
            background = context.getDrawable(R.drawable.bg_sheet_drag_handle)
        })

        root.addView(TextView(context).apply {
            text = context.getString(R.string.video_sheet_title)
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(onSurface)
        })

        val hint = if (pageHost.isNotEmpty()) {
            context.getString(R.string.video_sheet_hint_host, pageHost)
        } else {
            context.getString(R.string.video_sheet_hint)
        }
        root.addView(TextView(context).apply {
            text = hint
            textSize = 13f
            setTextColor(onVariant)
            setPadding(0, dp(4), 0, dp(10))
        })

        // Uzun listelerde (en fazla 12 aday) alt sayfa ekranı aşmasın:
        // satırlar kaydırılabilir bir kapsayıcıya konur ve yüksekliği
        // ekranın yarısıyla sınırlanır.
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (c in candidates) {
            rows.addView(buildRow(dialog, c, onSurface, onVariant, primary) { dp(it) })
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        scroll.addView(
            rows,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        dialog.setContentView(root)
        dialog.setOnShowListener {
            scroll.post {
                val maxHeight = (context.resources.displayMetrics.heightPixels * 0.55f).toInt()
                if (scroll.height > maxHeight) {
                    scroll.layoutParams = scroll.layoutParams.apply { height = maxHeight }
                    scroll.requestLayout()
                }
            }
        }
        dialog.show()
    }

    private fun buildRow(
        dialog: BottomSheetDialog,
        c: VideoSniffer.Candidate,
        onSurface: Int,
        onVariant: Int,
        primary: Int,
        dp: (Int) -> Int
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Kind badge + file name on the first line.
        texts.addView(TextView(context).apply {
            text = c.kind.uppercase(Locale.ROOT)
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(primary)
        })
        texts.addView(TextView(context).apply {
            text = fileNameOf(c)
            textSize = 15f
            setTextColor(onSurface)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(2), 0, dp(2))
        })
        texts.addView(TextView(context).apply {
            text = c.url
            textSize = 12f
            setTextColor(onVariant)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts)

        val button = MaterialButton(context).apply {
            text = context.getString(R.string.video_download_action)
            textSize = 14f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(12) }
            setOnClickListener {
                dialog.dismiss()
                onDownload(c)
            }
        }
        row.addView(button)
        return row
    }

    /**
     * Human-readable file name from the URL path. Falls back to
     * "video.<kind>" when the path has no usable segment.
     */
    private fun fileNameOf(c: VideoSniffer.Candidate): String {
        val path = c.url.substringBefore('#').substringBefore('?')
        val seg = path.substringAfterLast('/')
        val name = try {
            URLDecoder.decode(seg, "UTF-8")
        } catch (_: Throwable) {
            seg
        }
        if (name.isEmpty() || !name.contains('.')) {
            return context.getString(R.string.video_sheet_untitled, c.kind.uppercase(Locale.ROOT))
        }
        return name
    }
}
