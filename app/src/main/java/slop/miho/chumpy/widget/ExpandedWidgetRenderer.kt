package slop.miho.chumpy.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import slop.miho.chumpy.R
import slop.miho.chumpy.core.TunnelState
import slop.miho.chumpy.data.FlagStyle
import slop.miho.chumpy.data.SettingsStore
import slop.miho.chumpy.data.TrafficFormat
import slop.miho.chumpy.ui.theme.OrbWidgetColors
import slop.miho.chumpy.widget.WidgetRenderer.FrameF
import kotlin.math.max
import kotlin.math.min

/** Variant selector matching the three rectangular home-screen widget providers. */
enum class ExtendedWidgetKind {
    COMPACT_2X1,
    STRIP_4X1,
    EXPANDED_4X2,
}

/** Normalized subscription quota & expiry readout derived from subscription-userinfo. */
data class WidgetSubscriptionInfo(
    /** Short days label, e.g. "14 d left", "∞", "expired", or null when unreported. */
    val daysLabel: String?,
    /** Traffic line, e.g. "12.4 / 100.0 GiB", or null when unreported. */
    val trafficLabel: String?,
    /** 0..1 remaining share for the progress bar, or null when no limit/expiry bar applies. */
    val progress: Float?,
    val isExpired: Boolean = false,
)

data class ExtendedWidgetData(
    val state: TunnelState,
    val flag: String?,
    val serverName: String,
    val subscriptionName: String?,
    val statusLabel: String,
    val subscriptionInfo: WidgetSubscriptionInfo,
    val telemetry: WidgetTelemetry,
    val noDataLabel: String,
    val pingTitleLabel: String,
    val pingUnitLabel: String,
    val pingActionLabel: String,
    val downLabel: String,
    val upLabel: String,
)

/**
 * Pure float geometry for all three rectangular widgets, shared between [ExpandedWidgetRenderer]
 * and [BaseInfoWidget]'s touch zones (tested directly on JVM without Robolectric).
 */
internal object ExtendedWidgetGeometry {
    fun toggleBox(kind: ExtendedWidgetKind, w: Float, h: Float): FrameF {
        val width = max(1f, w)
        val height = max(1f, h)
        return when (kind) {
            ExtendedWidgetKind.COMPACT_2X1, ExtendedWidgetKind.STRIP_4X1 -> {
                val pad = (height * 0.14f).coerceIn(6f, 20f)
                val side = (height - pad * 2f).coerceIn(24f, min(height * 0.78f, width * 0.34f))
                val right = width - pad
                val top = (height - side) / 2f
                FrameF(right - side, top, right, top + side)
            }
            ExtendedWidgetKind.EXPANDED_4X2 -> {
                val pad = (min(width, height) * 0.08f).coerceIn(10f, 26f)
                val headerBottom = height * 0.34f
                val side = (headerBottom - pad).coerceIn(28f, height * 0.28f)
                val right = width - pad
                val top = pad + ((headerBottom - pad) - side) / 2f
                FrameF(right - side, top, right, top + side)
            }
        }
    }

    fun pingBox(kind: ExtendedWidgetKind, w: Float, h: Float): FrameF? {
        val width = max(1f, w)
        val height = max(1f, h)
        return when (kind) {
            ExtendedWidgetKind.COMPACT_2X1 -> null
            ExtendedWidgetKind.STRIP_4X1 -> {
                val toggle = toggleBox(kind, width, height)
                val gap = (height * 0.10f).coerceIn(6f, 16f)
                val pillW = (width * 0.21f).coerceIn(68f, width * 0.28f)
                val right = (toggle.left - gap).coerceAtLeast(pillW + 4f)
                val left = (right - pillW).coerceAtLeast(4f)
                FrameF(left, toggle.top, right, toggle.bottom)
            }
            ExtendedWidgetKind.EXPANDED_4X2 -> {
                val pad = (min(width, height) * 0.08f).coerceIn(10f, 26f)
                val gap = (min(width, height) * 0.045f).coerceIn(6f, 14f)
                val headerBottom = height * 0.35f
                val footerTop = height * 0.72f
                val midTop = headerBottom + gap
                val midBottom = (footerTop - gap).coerceAtLeast(midTop + 20f)
                val innerW = width - pad * 2f
                val pingW = (innerW * 0.31f).coerceIn(72f, innerW * 0.42f)
                val right = width - pad
                FrameF(right - pingW, midTop, right, midBottom)
            }
        }
    }

    fun subscriptionBox(w: Float, h: Float): FrameF {
        val width = max(1f, w)
        val height = max(1f, h)
        val pad = (min(width, height) * 0.08f).coerceIn(10f, 26f)
        val gap = (min(width, height) * 0.045f).coerceIn(6f, 14f)
        val ping = pingBox(ExtendedWidgetKind.EXPANDED_4X2, width, height)!!
        val right = (ping.left - gap).coerceAtLeast(pad + 20f)
        return FrameF(pad, ping.top, right, ping.bottom)
    }

    fun speedBoxes(w: Float, h: Float): Pair<FrameF, FrameF> {
        val width = max(1f, w)
        val height = max(1f, h)
        val pad = (min(width, height) * 0.08f).coerceIn(10f, 26f)
        val gap = (min(width, height) * 0.045f).coerceIn(6f, 14f)
        val top = height * 0.72f
        val bottom = (height - pad).coerceAtLeast(top + 16f)
        val halfW = ((width - pad * 2f - gap) / 2f).coerceAtLeast(16f)
        val down = FrameF(pad, top, pad + halfW, bottom)
        val up = FrameF(down.right + gap, top, width - pad, bottom)
        return down to up
    }
}

/**
 * Draws the 2×1, 4×1, and 4×2 widgets in Chumpy's Material 3 Expressive visual style,
 * reusing the bundled Inter + Twemoji fonts and system Monet / theme colors.
 */
object ExpandedWidgetRenderer {
    private val COLOR_GREEN = 0xFF4CAF50.toInt()
    private val COLOR_AMBER = 0xFFF59E0B.toInt()
    private val COLOR_RED = 0xFFEF5350.toInt()

    @Volatile
    private var inter: Typeface? = null

    @Volatile
    private var twemoji: Typeface? = null

    fun render(
        context: Context,
        kind: ExtendedWidgetKind,
        width: Int,
        height: Int,
        data: ExtendedWidgetData,
        colors: OrbWidgetColors,
    ): Bitmap {
        if (width <= 0 || height <= 0) return createBitmap(1, 1)
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val flagStyle = SettingsStore.settings(context).value.flagStyle
        when (kind) {
            ExtendedWidgetKind.COMPACT_2X1 -> drawCompact(context, canvas, width.toFloat(), height.toFloat(), data, colors, flagStyle)
            ExtendedWidgetKind.STRIP_4X1 -> drawStrip(context, canvas, width.toFloat(), height.toFloat(), data, colors, flagStyle)
            ExtendedWidgetKind.EXPANDED_4X2 -> drawExpanded(context, canvas, width.toFloat(), height.toFloat(), data, colors, flagStyle)
        }
        return bitmap
    }

    private fun drawCardBackground(canvas: Canvas, w: Float, h: Float, radius: Float, colors: OrbWidgetColors) {
        val rect = RectF(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, fillPaint(colors.background))
        val strokeColor = ColorUtils.setAlphaComponent(colors.onBackground, 22)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, min(w, h) * 0.012f)
            color = strokeColor
        }
        val inset = stroke.strokeWidth / 2f
        canvas.drawRoundRect(RectF(inset, inset, w - inset, h - inset), radius - inset, radius - inset, stroke)
    }

    private fun subCardColor(colors: OrbWidgetColors): Int =
        ColorUtils.blendARGB(colors.background, colors.surfaceContainerHighest, 0.72f)

    private fun drawCompact(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        data: ExtendedWidgetData,
        colors: OrbWidgetColors,
        flagStyle: FlagStyle,
    ) {
        val radius = min(h * 0.44f, 52f)
        drawCardBackground(canvas, w, h, radius, colors)

        val toggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.COMPACT_2X1, w, h)
        val pad = (h * 0.14f).coerceIn(6f, 20f)
        val flagSize = toggle.height()
        val flagCenterX = pad + flagSize / 2f
        val flagCenterY = h / 2f

        val tileFill = if (data.state == TunnelState.UP) {
            ColorUtils.blendARGB(colors.background, colors.primary, 0.18f)
        } else {
            subCardColor(colors)
        }
        canvas.drawCircle(flagCenterX, flagCenterY, flagSize / 2f, fillPaint(tileFill))
        drawFlagOrGlobe(context, canvas, data.flag, flagStyle, flagCenterX, flagCenterY, flagSize * 0.62f, colors.onSurfaceVariant)

        // Text column between flag tile and connect button.
        val textLeft = pad + flagSize + pad * 0.8f
        val textRight = toggle.left - pad * 0.8f
        val avail = max(10f, textRight - textLeft)

        val titlePaint = textPaint(context, (h * 0.23f).coerceIn(13f, 26f), colors.onBackground, bold = true)
        val title = TextUtils.ellipsize(data.serverName, titlePaint, avail, TextUtils.TruncateAt.END).toString()
        val metaPaint = textPaint(
            context,
            (h * 0.17f).coerceIn(10f, 19f),
            ColorUtils.setAlphaComponent(colors.onBackground, 185),
            bold = false,
        )
        val pingShort = formatPingShort(data)
        val metaText = if (data.state == TunnelState.UP && pingShort != null) {
            "${data.statusLabel} · $pingShort"
        } else {
            data.statusLabel
        }
        val dotColor = stateDotColor(data.state, colors)
        val dotR = max(3f, metaPaint.textSize * 0.26f)
        val lineGap = h * 0.05f
        val totalH = titlePaint.fontSpacing + lineGap + metaPaint.fontSpacing
        val firstBaseline = (h - totalH) / 2f - titlePaint.fontMetrics.top
        canvas.drawText(title, textLeft, firstBaseline, titlePaint)

        val secondBaseline = firstBaseline + titlePaint.fontSpacing + lineGap
        val dotCy = secondBaseline + (metaPaint.fontMetrics.ascent + metaPaint.fontMetrics.descent) / 2f
        canvas.drawCircle(textLeft + dotR, dotCy, dotR, fillPaint(dotColor))
        val metaLeft = textLeft + dotR * 2f + max(4f, h * 0.05f)
        val metaAvail = max(10f, textRight - metaLeft)
        val ellipsizedMeta = TextUtils.ellipsize(metaText, metaPaint, metaAvail, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsizedMeta, metaLeft, secondBaseline, metaPaint)

        drawToggleButton(context, canvas, toggle, data.state, colors)
    }

    private fun drawStrip(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        data: ExtendedWidgetData,
        colors: OrbWidgetColors,
        flagStyle: FlagStyle,
    ) {
        val radius = min(h * 0.40f, 52f)
        drawCardBackground(canvas, w, h, radius, colors)

        val toggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.STRIP_4X1, w, h)
        val ping = ExtendedWidgetGeometry.pingBox(ExtendedWidgetKind.STRIP_4X1, w, h)!!
        val pad = (h * 0.14f).coerceIn(6f, 20f)
        val flagSize = toggle.height()
        val flagCenterX = pad + flagSize / 2f
        val flagCenterY = h / 2f
        val tileFill = if (data.state == TunnelState.UP) {
            ColorUtils.blendARGB(colors.background, colors.primary, 0.18f)
        } else {
            subCardColor(colors)
        }
        canvas.drawRoundRect(
            RectF(pad, flagCenterY - flagSize / 2f, pad + flagSize, flagCenterY + flagSize / 2f),
            flagSize * 0.30f,
            flagSize * 0.30f,
            fillPaint(tileFill),
        )
        drawFlagOrGlobe(context, canvas, data.flag, flagStyle, flagCenterX, flagCenterY, flagSize * 0.62f, colors.onSurfaceVariant)

        // Middle info column: server name + live speed (when UP) or subscription days/quota (when DOWN).
        val textLeft = pad + flagSize + pad * 0.9f
        val textRight = ping.left - pad * 0.8f
        val avail = max(10f, textRight - textLeft)

        val titlePaint = textPaint(context, (h * 0.23f).coerceIn(13f, 28f), colors.onBackground, bold = true)
        val metaPaint = textPaint(
            context,
            (h * 0.17f).coerceIn(10f, 20f),
            ColorUtils.setAlphaComponent(colors.onBackground, 185),
            bold = false,
        )
        val title = TextUtils.ellipsize(data.serverName, titlePaint, avail, TextUtils.TruncateAt.END).toString()
        val subHint = listOfNotNull(data.subscriptionInfo.daysLabel, data.subscriptionInfo.trafficLabel)
            .joinToString(" · ")
            .ifBlank { data.noDataLabel }
        val meta = if (data.state == TunnelState.UP) {
            TrafficFormat.formatDualRate(data.telemetry.downBps, data.telemetry.upBps)
        } else {
            "${data.statusLabel} · $subHint"
        }
        val dotR = max(3f, metaPaint.textSize * 0.25f)
        val lineGap = h * 0.04f
        val totalH = titlePaint.fontSpacing + lineGap + metaPaint.fontSpacing
        val firstBaseline = (h - totalH) / 2f - titlePaint.fontMetrics.top
        canvas.drawText(title, textLeft, firstBaseline, titlePaint)

        val secondBaseline = firstBaseline + titlePaint.fontSpacing + lineGap
        val dotCy = secondBaseline + (metaPaint.fontMetrics.ascent + metaPaint.fontMetrics.descent) / 2f
        canvas.drawCircle(textLeft + dotR, dotCy, dotR, fillPaint(stateDotColor(data.state, colors)))
        val metaLeft = textLeft + dotR * 2f + max(4f, h * 0.05f)
        val metaAvail = max(10f, textRight - metaLeft)
        canvas.drawText(
            TextUtils.ellipsize(meta, metaPaint, metaAvail, TextUtils.TruncateAt.END).toString(),
            metaLeft,
            secondBaseline,
            metaPaint,
        )

        // Ping pill (tappable to refresh).
        val pingRadius = ping.height() * 0.30f
        canvas.drawRoundRect(RectF(ping.left, ping.top, ping.right, ping.bottom), pingRadius, pingRadius, fillPaint(subCardColor(colors)))
        val pingText = formatPingShort(data) ?: "—"
        val pingColor = pingValueColor(data.telemetry.pingMillis, colors.onBackground)
        val pingPaint = textPaint(context, (h * 0.175f).coerceIn(11f, 22f), pingColor, bold = true)
        val iconSize = ping.height() * 0.32f
        val iconCx = ping.right - ping.height() * 0.28f
        drawVector(context, R.drawable.ic_renew, ColorUtils.setAlphaComponent(colors.onBackground, 170), canvas, iconCx, ping.centerY(), iconSize)
        val pingAvail = max(8f, (iconCx - iconSize * 0.65f) - (ping.left + 8f))
        val pShown = TextUtils.ellipsize(pingText, pingPaint, pingAvail, TextUtils.TruncateAt.END).toString()
        val pWidth = pingPaint.measureText(pShown)
        val pLeft = ping.left + ((iconCx - iconSize * 0.65f) - ping.left - pWidth) / 2f
        val pBaseline = ping.centerY() - (pingPaint.fontMetrics.ascent + pingPaint.fontMetrics.descent) / 2f
        canvas.drawText(pShown, max(ping.left + 6f, pLeft), pBaseline, pingPaint)

        drawToggleButton(context, canvas, toggle, data.state, colors)
    }

    private fun drawExpanded(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        data: ExtendedWidgetData,
        colors: OrbWidgetColors,
        flagStyle: FlagStyle,
    ) {
        val short = min(w, h)
        val outerRadius = (short * 0.17f).coerceIn(22f, 56f)
        drawCardBackground(canvas, w, h, outerRadius, colors)

        val pad = (short * 0.08f).coerceIn(10f, 26f)
        val toggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.EXPANDED_4X2, w, h)
        val flagSize = toggle.height()
        val headerCy = toggle.centerY()

        // ---- Header: Flag + Server + Subscription/Status + Power button
        val tileFill = if (data.state == TunnelState.UP) {
            ColorUtils.blendARGB(colors.background, colors.primary, 0.18f)
        } else {
            subCardColor(colors)
        }
        canvas.drawRoundRect(
            RectF(pad, headerCy - flagSize / 2f, pad + flagSize, headerCy + flagSize / 2f),
            flagSize * 0.30f,
            flagSize * 0.30f,
            fillPaint(tileFill),
        )
        drawFlagOrGlobe(context, canvas, data.flag, flagStyle, pad + flagSize / 2f, headerCy, flagSize * 0.62f, colors.onSurfaceVariant)

        val textLeft = pad + flagSize + pad * 0.75f
        val textRight = toggle.left - pad * 0.75f
        val titleAvail = max(10f, textRight - textLeft)

        val titlePaint = textPaint(context, (short * 0.10f).coerceIn(14f, 30f), colors.onBackground, bold = true)
        val subPaint = textPaint(
            context,
            (short * 0.072f).coerceIn(10f, 22f),
            ColorUtils.setAlphaComponent(colors.onBackground, 185),
            bold = false,
        )
        val totalHeaderTextH = titlePaint.fontSpacing + subPaint.fontSpacing
        val hBaseline1 = headerCy - totalHeaderTextH / 2f - titlePaint.fontMetrics.top
        canvas.drawText(
            TextUtils.ellipsize(data.serverName, titlePaint, titleAvail, TextUtils.TruncateAt.END).toString(),
            textLeft,
            hBaseline1,
            titlePaint,
        )
        val hBaseline2 = hBaseline1 + titlePaint.fontSpacing
        val dotR = max(3f, subPaint.textSize * 0.25f)
        val dotCy = hBaseline2 + (subPaint.fontMetrics.ascent + subPaint.fontMetrics.descent) / 2f
        canvas.drawCircle(textLeft + dotR, dotCy, dotR, fillPaint(stateDotColor(data.state, colors)))
        val subLine = listOfNotNull(data.statusLabel, data.subscriptionName?.takeIf { it.isNotBlank() })
            .joinToString(" · ")
        val subLeft = textLeft + dotR * 2f + max(5f, short * 0.025f)
        canvas.drawText(
            TextUtils.ellipsize(subLine, subPaint, max(10f, textRight - subLeft), TextUtils.TruncateAt.END).toString(),
            subLeft,
            hBaseline2,
            subPaint,
        )

        drawToggleButton(context, canvas, toggle, data.state, colors)

        // ---- Middle row: Subscription info card + Ping card
        val subBox = ExtendedWidgetGeometry.subscriptionBox(w, h)
        val pingBox = ExtendedWidgetGeometry.pingBox(ExtendedWidgetKind.EXPANDED_4X2, w, h)!!
        val innerRadius = (short * 0.11f).coerceIn(14f, 32f)
        val subCardFill = subCardColor(colors)

        // Subscription card
        canvas.drawRoundRect(RectF(subBox.left, subBox.top, subBox.right, subBox.bottom), innerRadius, innerRadius, fillPaint(subCardFill))
        val sPadX = (subBox.height() * 0.18f).coerceIn(10f, 22f)
        val sAvail = max(10f, subBox.width() - sPadX * 2f)
        val sTopPaint = textPaint(
            context,
            (subBox.height() * 0.24f).coerceIn(12f, 26f),
            if (data.subscriptionInfo.isExpired) COLOR_RED else colors.onBackground,
            bold = true,
        )
        val sSubPaint = textPaint(
            context,
            (subBox.height() * 0.18f).coerceIn(10f, 20f),
            ColorUtils.setAlphaComponent(colors.onBackground, 180),
            bold = false,
        )
        val daysLine = data.subscriptionInfo.daysLabel ?: data.noDataLabel
        val trafficLine = data.subscriptionInfo.trafficLabel
        val hasBar = data.subscriptionInfo.progress != null
        val barH = max(4f, subBox.height() * 0.085f)
        val barGap = subBox.height() * 0.10f
        val contentH = sTopPaint.fontSpacing +
            (if (trafficLine != null) sSubPaint.fontSpacing else 0f) +
            (if (hasBar) barGap + barH else 0f)
        val sBase1 = subBox.centerY() - contentH / 2f - sTopPaint.fontMetrics.top
        canvas.drawText(
            TextUtils.ellipsize(daysLine, sTopPaint, sAvail, TextUtils.TruncateAt.END).toString(),
            subBox.left + sPadX,
            sBase1,
            sTopPaint,
        )
        var cursorY = sBase1 + sTopPaint.fontMetrics.descent
        if (trafficLine != null) {
            val sBase2 = sBase1 + sTopPaint.fontSpacing
            canvas.drawText(
                TextUtils.ellipsize(trafficLine, sSubPaint, sAvail, TextUtils.TruncateAt.END).toString(),
                subBox.left + sPadX,
                sBase2,
                sSubPaint,
            )
            cursorY = sBase2 + sSubPaint.fontMetrics.descent
        }
        data.subscriptionInfo.progress?.let { ratio ->
            val barTop = (cursorY + barGap).coerceAtMost(subBox.bottom - barH - 6f)
            val barRect = RectF(subBox.left + sPadX, barTop, subBox.right - sPadX, barTop + barH)
            canvas.drawRoundRect(
                barRect,
                barH / 2f,
                barH / 2f,
                fillPaint(ColorUtils.setAlphaComponent(colors.onBackground, 42)),
            )
            val clamped = ratio.coerceIn(0f, 1f)
            val fillColor = when {
                data.subscriptionInfo.isExpired || clamped < 0.25f -> COLOR_RED
                clamped < 0.45f -> COLOR_AMBER
                else -> colors.primary
            }
            val fillW = max(barH, barRect.width() * clamped)
            canvas.drawRoundRect(
                RectF(barRect.left, barRect.top, min(barRect.right, barRect.left + fillW), barRect.bottom),
                barH / 2f,
                barH / 2f,
                fillPaint(fillColor),
            )
        }

        // Ping card (whole card triggers manual ping refresh).
        canvas.drawRoundRect(RectF(pingBox.left, pingBox.top, pingBox.right, pingBox.bottom), innerRadius, innerRadius, fillPaint(subCardFill))
        val pPadX = (pingBox.height() * 0.17f).coerceIn(10f, 20f)
        val pLabelPaint = textPaint(
            context,
            (pingBox.height() * 0.165f).coerceIn(9f, 18f),
            ColorUtils.setAlphaComponent(colors.onBackground, 175),
            bold = true,
        )
        val pValText = formatPingShort(data) ?: "—"
        val pValPaint = textPaint(
            context,
            (pingBox.height() * 0.255f).coerceIn(12f, 28f),
            pingValueColor(data.telemetry.pingMillis, colors.onBackground),
            bold = true,
        )
        val pTopBaseline = pingBox.top + pPadX - pLabelPaint.fontMetrics.top
        canvas.drawText(data.pingTitleLabel, pingBox.left + pPadX, pTopBaseline, pLabelPaint)
        val refreshSize = (pingBox.height() * 0.24f).coerceIn(12f, 24f)
        drawVector(
            context,
            R.drawable.ic_renew,
            ColorUtils.setAlphaComponent(colors.onBackground, 190),
            canvas,
            pingBox.right - pPadX - refreshSize * 0.4f,
            pingBox.top + pPadX + refreshSize * 0.4f,
            refreshSize,
        )
        val pValAvail = max(10f, pingBox.width() - pPadX * 2f)
        val pValBaseline = pingBox.bottom - pPadX - pValPaint.fontMetrics.descent
        canvas.drawText(
            TextUtils.ellipsize(pValText, pValPaint, pValAvail, TextUtils.TruncateAt.END).toString(),
            pingBox.left + pPadX,
            pValBaseline,
            pValPaint,
        )

        // ---- Bottom row: Real-time Download / Upload speed pills
        val (downBox, upBox) = ExtendedWidgetGeometry.speedBoxes(w, h)
        val speedRadius = (downBox.height() * 0.34f).coerceIn(10f, 26f)
        val downText = if (data.state == TunnelState.UP) TrafficFormat.formatRate(data.telemetry.downBps) else "0 B/s"
        val upText = if (data.state == TunnelState.UP) TrafficFormat.formatRate(data.telemetry.upBps) else "0 B/s"
        drawSpeedPill(
            context,
            canvas,
            downBox,
            speedRadius,
            subCardFill,
            "↓",
            if (data.state == TunnelState.UP) COLOR_GREEN else ColorUtils.setAlphaComponent(colors.onBackground, 130),
            data.downLabel,
            downText,
            colors.onBackground,
            active = data.state == TunnelState.UP,
        )
        drawSpeedPill(
            context,
            canvas,
            upBox,
            speedRadius,
            subCardFill,
            "↑",
            if (data.state == TunnelState.UP) colors.primary else ColorUtils.setAlphaComponent(colors.onBackground, 130),
            data.upLabel,
            upText,
            colors.onBackground,
            active = data.state == TunnelState.UP,
        )
    }

    private fun drawSpeedPill(
        context: Context,
        canvas: Canvas,
        box: FrameF,
        radius: Float,
        bgColor: Int,
        arrow: String,
        arrowColor: Int,
        label: String,
        value: String,
        textColor: Int,
        active: Boolean,
    ) {
        canvas.drawRoundRect(RectF(box.left, box.top, box.right, box.bottom), radius, radius, fillPaint(bgColor))
        val padX = (box.height() * 0.24f).coerceIn(8f, 18f)
        val arrowPaint = textPaint(context, (box.height() * 0.38f).coerceIn(12f, 26f), arrowColor, bold = true)
        val valColor = if (active) textColor else ColorUtils.setAlphaComponent(textColor, 140)
        val valPaint = textPaint(context, (box.height() * 0.30f).coerceIn(11f, 22f), valColor, bold = true)
        val lblPaint = textPaint(
            context,
            (box.height() * 0.22f).coerceIn(9f, 16f),
            ColorUtils.setAlphaComponent(textColor, 155),
            bold = false,
        )
        val cy = box.centerY()
        val arrowBaseline = cy - (arrowPaint.fontMetrics.ascent + arrowPaint.fontMetrics.descent) / 2f
        canvas.drawText(arrow, box.left + padX, arrowBaseline, arrowPaint)
        val arrowW = arrowPaint.measureText(arrow)
        val contentLeft = box.left + padX + arrowW + max(6f, box.height() * 0.14f)
        val rightEdge = box.right - padX
        val valW = valPaint.measureText(value)
        val valAvail = max(10f, rightEdge - contentLeft)
        val vShown = TextUtils.ellipsize(value, valPaint, valAvail, TextUtils.TruncateAt.END).toString()
        val valBaseline = cy - (valPaint.fontMetrics.ascent + valPaint.fontMetrics.descent) / 2f
        val vDrawX = max(contentLeft, rightEdge - min(valW, valAvail))
        canvas.drawText(vShown, vDrawX, valBaseline, valPaint)
        val lblAvail = vDrawX - contentLeft - 6f
        if (lblAvail > 24f) {
            val lblBaseline = cy - (lblPaint.fontMetrics.ascent + lblPaint.fontMetrics.descent) / 2f
            canvas.drawText(
                TextUtils.ellipsize(label, lblPaint, lblAvail, TextUtils.TruncateAt.END).toString(),
                contentLeft,
                lblBaseline,
                lblPaint,
            )
        }
    }

    private fun drawToggleButton(
        context: Context,
        canvas: Canvas,
        box: FrameF,
        state: TunnelState,
        colors: OrbWidgetColors,
    ) {
        val up = state == TunnelState.UP
        val fill = if (up) colors.primary else colors.onPrimary
        val glyph = if (up) colors.onPrimary else colors.primary
        val d = min(box.width(), box.height())
        canvas.drawRoundRect(RectF(box.left, box.top, box.right, box.bottom), d * 0.34f, d * 0.34f, fillPaint(fill))
        drawVector(context, R.drawable.ic_power, glyph, canvas, box.centerX(), box.centerY(), d * 0.48f)
    }

    private fun stateDotColor(state: TunnelState, colors: OrbWidgetColors): Int = when (state) {
        TunnelState.UP -> COLOR_GREEN
        TunnelState.CONNECTING, TunnelState.DISCONNECTING -> COLOR_AMBER
        TunnelState.DOWN -> ColorUtils.setAlphaComponent(colors.onBackground, 110)
    }

    private fun pingValueColor(pingMillis: Long?, defaultColor: Int): Int = when {
        pingMillis == null || pingMillis == WidgetTelemetry.PING_MEASURING -> defaultColor
        pingMillis < 0L || pingMillis > 300L -> COLOR_RED
        pingMillis >= 120L -> COLOR_AMBER
        else -> COLOR_GREEN
    }

    private fun formatPingShort(data: ExtendedWidgetData): String? = when (val p = data.telemetry.pingMillis) {
        null -> null
        WidgetTelemetry.PING_MEASURING -> "…"
        WidgetTelemetry.PING_FAILED -> "—"
        else -> "$p ${data.pingUnitLabel}"
    }

    private fun drawFlagOrGlobe(
        context: Context,
        canvas: Canvas,
        flag: String?,
        style: FlagStyle,
        cx: Float,
        cy: Float,
        size: Float,
        tint: Int,
    ) {
        if (!flag.isNullOrBlank() && style != FlagStyle.GLOBE && size > 0f) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size * 0.85f
                if (style == FlagStyle.TWEMOJI) typeface = twemojiTypeface(context)
            }
            val text = flag.trim()
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, (size * 4f).toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            canvas.withTranslation(cx - layout.width / 2f, cy - layout.height / 2f) {
                layout.draw(this)
            }
        } else {
            drawVector(context, R.drawable.ic_public, tint, canvas, cx, cy, size)
        }
    }

    private fun fillPaint(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color }

    private fun textPaint(context: Context, size: Float, color: Int, bold: Boolean): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            interTypeface(context)?.let { tf ->
                typeface = tf
                if (bold) runCatching { fontVariationSettings = "'wght' 650" }
            }
            if (bold && typeface == null) isFakeBoldText = true
        }

    private fun drawVector(
        context: Context,
        res: Int,
        tint: Int,
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
    ) {
        val drawable = context.getDrawable(res)?.mutate() ?: return
        drawable.setTint(tint)
        val half = size / 2f
        drawable.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        drawable.draw(canvas)
    }

    private fun interTypeface(context: Context): Typeface? {
        inter?.let { return it }
        return ResourcesCompat.getFont(context, R.font.inter_variable).also { inter = it }
    }

    private fun twemojiTypeface(context: Context): Typeface? {
        twemoji?.let { return it }
        return ResourcesCompat.getFont(context, R.font.twemoji).also { twemoji = it }
    }
}
