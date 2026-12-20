package com.badminton.wear.mobile.ui.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.badminton.wear.dsp.RallyAnalyzer
import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.data.db.MobileShotEntity
import com.badminton.wear.mobile.ui.screens.formatDuration
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates a high-resolution 1080x1350 OLED Bento Match Card PNG and opens the Android share sheet.
 */
object MatchCardGenerator {

    private const val WIDTH = 1080
    private const val HEIGHT = 1350

    fun shareMatchCard(
        context: Context,
        session: MobileSessionEntity,
        shots: List<MobileShotEntity>
    ) {
        val bitmap = renderMatchCardBitmap(session, shots)
        val dir = File(context.cacheDir, "shared_cards").apply { if (!exists()) mkdirs() }
        val outFile = File(dir, "BadmintonLab_match_${session.id}.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "BadmintonLab • Max švih ${String.format(Locale.US, "%.0f", session.maxSwingSpeedKmh)} km/h • ${session.totalShots} úderov")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Zdieľať kartu zápasu"))
    }

    private fun renderMatchCardBitmap(
        session: MobileSessionEntity,
        shots: List<MobileShotEntity>
    ): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgColor = Color.parseColor("#070A0E")
        val cardColor = Color.parseColor("#121923")
        val lime = Color.parseColor("#C6FF00")
        val cyan = Color.parseColor("#00E5FF")
        val amber = Color.parseColor("#FFB300")
        val red = Color.parseColor("#FF4D6D")
        val white = Color.parseColor("#F5F7FA")
        val muted = Color.parseColor("#94A3B8")

        canvas.drawColor(bgColor)

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lime
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            textSize = 28f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bigValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = white
            textSize = 72f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val medValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = white
            textSize = 46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val dateStr = SimpleDateFormat("d. MMM yyyy • HH:mm", Locale.getDefault())
            .format(Date(session.startedAtEpochMs))

        // Header
        canvas.drawText("BADMINTONLAB", 64f, 108f, titlePaint)
        canvas.drawText(dateStr, 64f, 152f, subtitlePaint)

        val rallySummary = RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = shots.map { it.elapsedSessionMs },
            totalSessionDurationMs = session.durationSeconds * 1000L
        )
        val playSec = session.activePlaySeconds.takeIf { it > 0L }
            ?: (session.durationSeconds - session.totalBreakSeconds).coerceAtLeast(0L)

        // Row 1: Max Speed & Avg Speed Bento Tiles
        drawCard(canvas, cardPaint, 64f, 200f, 524f, 440f)
        canvas.drawText("MAX ŠVIH", 96f, 256f, labelPaint)
        bigValuePaint.color = lime
        canvas.drawText(String.format(Locale.US, "%.0f km/h", session.maxSwingSpeedKmh), 96f, 348f, bigValuePaint)
        val maxShuttle = shots.maxOfOrNull { it.estimatedShuttleSpeedKmh } ?: (session.maxSwingSpeedKmh * 1.65f)
        canvas.drawText(String.format(Locale.US, "Košík est. %.0f km/h", maxShuttle), 96f, 404f, subtitlePaint)

        drawCard(canvas, cardPaint, 556f, 200f, 1016f, 440f)
        canvas.drawText("PRIEMER & ÚDERY", 588f, 256f, labelPaint)
        bigValuePaint.color = white
        canvas.drawText(String.format(Locale.US, "%.0f km/h", session.avgSwingSpeedKmh), 588f, 348f, bigValuePaint)
        canvas.drawText("${session.totalShots} úderov spolu", 588f, 404f, subtitlePaint)

        // Row 2: Forehand / Backhand Split Bar
        drawCard(canvas, cardPaint, 64f, 472f, 1016f, 650f)
        canvas.drawText("FOREHAND / BACKHAND", 96f, 526f, labelPaint)
        val total = session.totalShots.coerceAtLeast(1)
        val fhRatio = (session.forehandCount.toFloat() / total).coerceIn(0f, 1f)
        medValuePaint.color = lime
        canvas.drawText(String.format(Locale.US, "FH %.0f%% (%d)", fhRatio * 100f, session.forehandCount), 96f, 586f, medValuePaint)
        medValuePaint.color = cyan
        val bhStr = String.format(Locale.US, "BH %.0f%% (%d)", (1f - fhRatio) * 100f, session.backhandCount)
        canvas.drawText(bhStr, 984f - medValuePaint.measureText(bhStr), 586f, medValuePaint)

        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        barPaint.color = cyan
        canvas.drawRoundRect(RectF(96f, 606f, 984f, 626f), 10f, 10f, barPaint)
        if (fhRatio > 0f) {
            barPaint.color = lime
            canvas.drawRoundRect(RectF(96f, 606f, 96f + (888f * fhRatio), 626f), 10f, 10f, barPaint)
        }

        // Row 3: Rallies & Breaks + HR / Calories
        drawCard(canvas, cardPaint, 64f, 682f, 524f, 942f)
        canvas.drawText("VÝMENY & PRESTÁVKY", 96f, 736f, labelPaint)
        medValuePaint.color = white
        canvas.drawText("${rallySummary.totalRallies} výmen • max ${rallySummary.longestRallyShots}", 96f, 800f, medValuePaint)
        canvas.drawText("Čistá hra: ${formatDuration(playSec)}", 96f, 856f, subtitlePaint)
        val brkText = if (session.breakCount > 0) {
            "Prestávky: ${session.breakCount}× (${formatDuration(session.totalBreakSeconds)})"
        } else {
            "Prestávky: 0"
        }
        subtitlePaint.color = amber
        canvas.drawText(brkText, 96f, 902f, subtitlePaint)
        subtitlePaint.color = muted

        drawCard(canvas, cardPaint, 556f, 682f, 1016f, 942f)
        canvas.drawText("TEP & KALÓRIE", 588f, 736f, labelPaint)
        medValuePaint.color = red
        val hrHeadline = if (session.avgHeartRateBpm > 0) {
            "${session.avgHeartRateBpm} / ${maxOf(session.avgHeartRateBpm, session.maxHeartRateBpm)} bpm"
        } else {
            "-- bpm"
        }
        canvas.drawText(hrHeadline, 588f, 800f, medValuePaint)
        val recText = session.hrRecoveryBpm?.let { "HR Recovery: -$it bpm/min" } ?: "HR Recovery: --"
        canvas.drawText(recText, 588f, 856f, subtitlePaint)
        val kcalText = if (session.caloriesKcal > 0) "Energia: ${session.caloriesKcal} kcal" else "Trvanie: ${formatDuration(session.durationSeconds)}"
        canvas.drawText(kcalText, 588f, 902f, subtitlePaint)

        // Row 4: Mini Swing Speed Sparkline Card
        drawCard(canvas, cardPaint, 64f, 974f, 1016f, 1256f)
        canvas.drawText("PRIEBEH RÝCHLOSTI ŠVIHU", 96f, 1028f, labelPaint)
        if (shots.size >= 2) {
            val minSpd = (shots.minOf { it.swingSpeedKmh } * 0.85f).coerceAtLeast(0f)
            val maxSpd = (shots.maxOf { it.swingSpeedKmh } * 1.1f).coerceAtLeast(60f)
            val spdRange = (maxSpd - minSpd).coerceAtLeast(10f)
            val chartLeft = 96f
            val chartRight = 984f
            val chartTop = 1060f
            val chartBottom = 1220f

            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val path = Path()
            shots.forEachIndexed { idx, s ->
                val x = chartLeft + (idx.toFloat() / (shots.size - 1)) * (chartRight - chartLeft)
                val y = chartBottom - ((s.swingSpeedKmh - minSpd) / spdRange).coerceIn(0f, 1f) * (chartBottom - chartTop)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, linePaint)
            shots.forEachIndexed { idx, s ->
                val x = chartLeft + (idx.toFloat() / (shots.size - 1)) * (chartRight - chartLeft)
                val y = chartBottom - ((s.swingSpeedKmh - minSpd) / spdRange).coerceIn(0f, 1f) * (chartBottom - chartTop)
                dotPaint.color = if (s.shotType == "FOREHAND") lime else cyan
                canvas.drawCircle(x, y, 7f, dotPaint)
            }
        }

        // Footer
        subtitlePaint.color = muted
        subtitlePaint.textSize = 22f
        canvas.drawText("Generated by BadmintonLab • Wear OS 200 Hz IMU Telemetry", 64f, 1308f, subtitlePaint)

        return bmp
    }

    private fun drawCard(canvas: Canvas, paint: Paint, left: Float, top: Float, right: Float, bottom: Float) {
        canvas.drawRoundRect(RectF(left, top, right, bottom), 28f, 28f, paint)
    }
}
