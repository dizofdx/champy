package slop.miho.chumpy.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import slop.miho.chumpy.R
import slop.miho.chumpy.data.FlagStyle
import java.util.Collections
import java.util.LinkedHashMap

/**
 * Renders only the compact country flag emoji into a small LRU-cached Bitmap so
 * native RemoteViews widgets stay crisp with Twemoji without allocating full-card bitmaps.
 */
internal object WidgetFlagRenderer {
    @Volatile
    private var twemoji: Typeface? = null

    private val cache: MutableMap<String, Bitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean = size > 32
        },
    )

    fun render(context: Context, flag: String?, style: FlagStyle): Bitmap? {
        if (flag.isNullOrBlank() || style == FlagStyle.GLOBE) return null
        val text = flag.trim()
        val key = "${style.name}:$text"
        cache[key]?.takeIf { !it.isRecycled }?.let { return it }

        val sizePx = 96
        val bitmap = createBitmap(sizePx, sizePx)
        val canvas = Canvas(bitmap)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizePx * 0.78f
            if (style == FlagStyle.TWEMOJI) typeface = twemojiTypeface(context)
        }
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, sizePx * 2)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        canvas.withTranslation((sizePx - layout.width) / 2f, (sizePx - layout.height) / 2f) {
            layout.draw(this)
        }
        cache[key] = bitmap
        return bitmap
    }

    private fun twemojiTypeface(context: Context): Typeface? {
        twemoji?.let { return it }
        return ResourcesCompat.getFont(context, R.font.twemoji).also { twemoji = it }
    }
}
