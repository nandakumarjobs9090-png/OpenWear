package com.openwear.ble

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class WatchFaceStyle(val label: String, val isAnimated: Boolean) {
    PHOTO("Custom Photo / GIF", false),
    NEON_PULSE("Neon Pulse (Animated)", true),
    RADAR_SWEEP("Radar Sweep (Animated)", true),
    STARFIELD("Starfield (Animated)", true),
    OCEAN_WAVE("Ocean Wave (Animated)", true)
}

/**
 * Builds UTE / GloryFit watch-face `.bin` files for the DIZO Watch R Talk Go (360x360, screenType=2).
 */
object WatchFaceBuilder {

    const val SCREEN = 360
    const val SCREEN_TYPE = 0

    const val TYPE_HAND_HOUR = 1
    const val TYPE_HAND_MIN = 2
    const val TYPE_HAND_SEC = 3
    const val TYPE_BACKGROUND = 10
    const val TYPE_AOD = 17

    class Element(
        val type: Int,
        val width: Int,
        val height: Int,
        val x: Int,
        val y: Int,
        val data: ByteArray,
        val animCnt: Int = 1,
        val animTimeMs: Int = 0
    )

    fun packRgb565(argb: IntArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height * 2)
        var j = 0
        for (i in 0 until width * height) {
            val p = argb[i]
            val r = (p ushr 19) and 0x1F
            val g = (p ushr 10) and 0x3F
            val b = (p ushr 3) and 0x1F
            val v = (r shl 11) or (g shl 5) or b
            out[j++] = ((v ushr 8) and 0xFF).toByte()
            out[j++] = (v and 0xFF).toByte()
        }
        return out
    }

    private fun le2(n: Int): ByteArray =
        byteArrayOf((n and 0xFF).toByte(), ((n ushr 8) and 0xFF).toByte())

    private fun le4(n: Int): ByteArray = byteArrayOf(
        (n and 0xFF).toByte(), ((n ushr 8) and 0xFF).toByte(),
        ((n ushr 16) and 0xFF).toByte(), ((n ushr 24) and 0xFF).toByte()
    )

    fun rleCompressFrame(px: ByteArray, width: Int, height: Int): ByteArray {
        val b = ByteArray(8 + px.size)
        b[0] = 0x30; b[1] = 0x10
        b[2] = ((width ushr 8) and 0xFF).toByte(); b[3] = (width and 0xFF).toByte()
        b[4] = ((height ushr 8) and 0xFF).toByte(); b[5] = (height and 0xFF).toByte()
        b[6] = 1; b[7] = 0x1B
        System.arraycopy(px, 0, b, 8, px.size)

        var rowDataOffset = height * 4
        val rowTable = ByteArrayOutputStream()
        val comp = ByteArrayOutputStream()

        for (row in 0 until height) {
            val rowStart = row * width * 2 + 8
            var runLen = 0
            var prevRunLen = 0
            var col = 0
            var runAnchor = 0
            var rowBytes = 0
            var prevToken = ByteArray(0)

            while (col < width) {
                val anchorIdx = rowStart + runAnchor * 2
                val curIdx = rowStart + col * 2
                if (b[anchorIdx] == b[curIdx] && b[anchorIdx + 1] == b[curIdx + 1] && runLen != 255) {
                    runLen++
                    col++
                    if (col < width) continue
                }
                val tok: ByteArray
                if (prevRunLen == 0) {
                    tok = byteArrayOf(1, runLen.toByte(), b[anchorIdx], b[anchorIdx + 1])
                } else if (prevRunLen == runLen && (prevToken[0].toInt() and 0xFF) < 255) {
                    tok = ByteArray(prevToken.size + 2)
                    System.arraycopy(prevToken, 0, tok, 0, prevToken.size)
                    tok[0] = ((prevToken[0].toInt() and 0xFF) + 1).toByte()
                    tok[prevToken.size] = b[anchorIdx]
                    tok[prevToken.size + 1] = b[anchorIdx + 1]
                } else {
                    comp.write(prevToken)
                    rowBytes += prevToken.size
                    tok = byteArrayOf(1, runLen.toByte(), b[anchorIdx], b[anchorIdx + 1])
                }
                if (col == width) {
                    comp.write(tok)
                    rowTable.write(le4(rowDataOffset))
                    rowBytes += tok.size
                    rowDataOffset += rowBytes
                    break
                }
                prevRunLen = runLen
                prevToken = tok
                runAnchor = col
                runLen = 0
            }
        }
        val body = rowTable.toByteArray() + comp.toByteArray()
        return le4(body.size) + body
    }

    fun assemble(width: Int, height: Int, elements: List<Element>): ByteArray {
        var offset = (elements.size + 1) * 24 + 2
        val seen = HashMap<Int, Int>()
        val blobs = ArrayList<ByteArray>()
        val starts = IntArray(elements.size)

        elements.forEachIndexed { i, e ->
            val hash = e.data.contentHashCode()
            val shared = seen[hash]
            if (shared != null && blobs.any { it.contentEquals(e.data) }) {
                starts[i] = shared
            } else {
                starts[i] = offset
                seen[hash] = offset
                blobs.add(e.data)
                offset += e.data.size
            }
        }

        val dir = ByteArrayOutputStream()
        elements.forEachIndexed { i, e ->
            dir.write(le2(e.type))
            dir.write(le2(e.width))
            dir.write(le4(starts[i]))
            dir.write(le2(e.height))
            dir.write(le2(e.x))
            dir.write(le2(e.y))
            dir.write(le2(e.animTimeMs))
            dir.write(e.animCnt and 0xFF)
            dir.write(ByteArray(7))
        }
        dir.write(byteArrayOf(0, 0))

        val payload = ByteArrayOutputStream()
        payload.write(dir.toByteArray())
        blobs.forEach { payload.write(it) }
        val payloadBytes = payload.toByteArray()
        val crc = CRC32().apply { update(payloadBytes) }.value

        val hasBg = if (elements.any { it.type == TYPE_BACKGROUND }) 1 else 0
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x71, 0xDE.toByte(), 0x41, 0x01))
        out.write(le4(payloadBytes.size))
        out.write(le4(crc.toInt()))
        out.write(le2(width))
        out.write(le2(height))
        out.write(SCREEN_TYPE)
        out.write(hasBg)
        out.write(0xFF)
        out.write(byteArrayOf(0x02, 0x0E, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        out.write(payloadBytes)
        return out.toByteArray()
    }

    fun buildPhotoDial(bgBitmap: Bitmap, accentColor: Int = Color.WHITE): ByteArray {
        val scaled = centerCrop360(bgBitmap)
        drawDialTicks(scaled, accentColor)
        val argb = IntArray(SCREEN * SCREEN)
        scaled.getPixels(argb, 0, SCREEN, 0, 0, SCREEN, SCREEN)
        val rle = rleCompressFrame(packRgb565(argb, SCREEN, SCREEN), SCREEN, SCREEN)
        val elems = mutableListOf(
            Element(TYPE_BACKGROUND, SCREEN, SCREEN, 0, 0, rle),
            Element(TYPE_AOD, SCREEN, SCREEN, 0, 0, rle)
        )
        elems.addAll(buildAnalogHands(accentColor))
        return assemble(SCREEN, SCREEN, elems)
    }

    fun buildAnimatedDial(frames: List<Bitmap>, frameDelayMs: Int = 150, accentColor: Int = Color.WHITE): ByteArray {
        val safeFrames = frames.take(10).ifEmpty { listOf(renderPresetFrame(WatchFaceStyle.NEON_PULSE, 0, accentColor)) }
        val hands = buildAnalogHands(accentColor)
        val overheadBytes = 320 + hands.sumOf { it.data.size }
        val maxTotalBytes = 980_000 // Watch 26 01 reports 0x00100000 (1,048,576 B) max dial size

        val blob = ByteArrayOutputStream()
        var firstRle = ByteArray(0)
        var keptFrames = 0
        for (idx in safeFrames.indices) {
            val scaled = centerCrop360(safeFrames[idx])
            drawDialTicks(scaled, accentColor)
            val argb = IntArray(SCREEN * SCREEN)
            scaled.getPixels(argb, 0, SCREEN, 0, 0, SCREEN, SCREEN)
            val rle = rleCompressFrame(packRgb565(argb, SCREEN, SCREEN), SCREEN, SCREEN)
            if (idx == 0) {
                firstRle = rle
                blob.write(rle)
                keptFrames = 1
            } else {
                val projected = overheadBytes + firstRle.size + blob.size() + rle.size
                if (projected > maxTotalBytes) break
                blob.write(rle)
                keptFrames++
            }
        }
        val animBytes = blob.toByteArray()
        val elems = mutableListOf(
            Element(TYPE_BACKGROUND, SCREEN, SCREEN, 0, 0, firstRle, animCnt = 1, animTimeMs = 0),
            Element(TYPE_AOD, SCREEN, SCREEN, 0, 0, animBytes, animCnt = keptFrames, animTimeMs = frameDelayMs)
        )
        elems.addAll(hands)
        return assemble(SCREEN, SCREEN, elems)
    }

    fun generateAnimatedPresetFrames(style: WatchFaceStyle, accentColor: Int, frameCount: Int = 8): List<Bitmap> {
        return (0 until frameCount).map { i -> renderPresetFrame(style, i, accentColor, frameCount) }
    }

    fun renderPresetFrame(style: WatchFaceStyle, frameIdx: Int, accentColor: Int, totalFrames: Int = 8): Bitmap {
        val bmp = Bitmap.createBitmap(SCREEN, SCREEN, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        val t = frameIdx.toFloat() / totalFrames.coerceAtLeast(1)
        val cx = SCREEN / 2f
        val cy = SCREEN / 2f

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        when (style) {
            WatchFaceStyle.NEON_PULSE -> {
                val pulse = 0.5f + 0.5f * sin(t * 2f * PI.toFloat())
                paint.style = Paint.Style.STROKE
                for (ring in 1..4) {
                    paint.color = accentColor
                    paint.alpha = (40 + 160 * pulse / ring).toInt().coerceIn(20, 255)
                    paint.strokeWidth = 6f + pulse * 6f
                    canvas.drawCircle(cx, cy, 45f * ring + pulse * 14f, paint)
                }
            }
            WatchFaceStyle.RADAR_SWEEP -> {
                paint.style = Paint.Style.STROKE
                paint.color = accentColor
                paint.alpha = 70
                paint.strokeWidth = 2f
                listOf(60f, 110f, 160f).forEach { r -> canvas.drawCircle(cx, cy, r, paint) }
                paint.style = Paint.Style.FILL
                paint.alpha = 140
                val angle = t * 360f
                canvas.drawArc(RectF(16f, 16f, SCREEN - 16f, SCREEN - 16f), angle, 45f, true, paint)
            }
            WatchFaceStyle.STARFIELD -> {
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                for (s in 0 until 45) {
                    val baseAngle = (s * 137.5f) * PI.toFloat() / 180f
                    val dist = ((s * 29 + frameIdx * 22) % 175).toFloat()
                    val r = 1.5f + (dist / 175f) * 3.5f
                    paint.alpha = (80 + (dist / 175f) * 175).toInt().coerceIn(50, 255)
                    canvas.drawCircle(cx + cos(baseAngle) * dist, cy + sin(baseAngle) * dist, r, paint)
                }
            }
            WatchFaceStyle.OCEAN_WAVE -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 5f
                for (w in 0..4) {
                    paint.color = accentColor
                    paint.alpha = 90 + w * 30
                    val yBase = 110f + w * 42f
                    var prevX = 0f
                    var prevY = yBase
                    for (x in 12..SCREEN step 12) {
                        val y = yBase + sin((x / 50f) + t * 2f * PI.toFloat() + w) * 16f
                        canvas.drawLine(prevX, prevY, x.toFloat(), y, paint)
                        prevX = x.toFloat()
                        prevY = y
                    }
                }
            }
            WatchFaceStyle.PHOTO -> Unit
        }
        return bmp
    }

    private fun drawDialTicks(bmp: Bitmap, accentColor: Int) {
        val canvas = Canvas(bmp)
        val cx = SCREEN / 2f
        val cy = SCREEN / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            alpha = 200
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until 12) {
            val a = (i * 30.0) * PI / 180.0
            val rIn = if (i % 3 == 0) 150f else 160f
            val rOut = 172f
            paint.strokeWidth = if (i % 3 == 0) 4f else 2f
            canvas.drawLine(
                cx + (cos(a) * rIn).toFloat(),
                cy + (sin(a) * rIn).toFloat(),
                cx + (cos(a) * rOut).toFloat(),
                cy + (sin(a) * rOut).toFloat(),
                paint
            )
        }
    }

    private fun buildAnalogHands(accentColor: Int): List<Element> {
        val hHand = renderHand(20, 118, accentColor, isSecond = false)
        val mHand = renderHand(14, 154, Color.WHITE, isSecond = false)
        val sHand = renderHand(6, 168, Color.parseColor("#FF5252"), isSecond = true)
        val cx = SCREEN / 2
        return listOf(
            Element(TYPE_HAND_HOUR, 20, 118, cx, cx, hHand),
            Element(TYPE_HAND_MIN, 14, 154, cx, cx, mHand),
            Element(TYPE_HAND_SEC, 6, 168, cx, cx, sHand)
        )
    }

    private fun renderHand(w: Int, h: Int, color: Int, isSecond: Boolean): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK) // black (0x0000) = transparent on the watch
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = if (color == Color.BLACK) Color.rgb(20, 20, 20) else color
            style = Paint.Style.FILL
        }
        val cx = w / 2f
        val pivotY = h - 18f
        val tip = maxOf(2f, w * 0.42f)
        val path = android.graphics.Path().apply {
            moveTo(1f, pivotY)
            lineTo(w - 1f, pivotY)
            lineTo(cx + tip / 2f, 2f)
            lineTo(cx - tip / 2f, 2f)
            close()
        }
        canvas.drawPath(path, fill)
        if (!isSecond) {
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = Color.rgb(35, 35, 35)
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawPath(path, edge)
        }
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return packRgb565(px, w, h)
    }

    fun centerCrop360(src: Bitmap): Bitmap {
        val size = min(src.width, src.height)
        val x = (src.width - size) / 2
        val y = (src.height - size) / 2
        val square = Bitmap.createBitmap(src, x, y, size, size)
        return if (size == SCREEN) square else Bitmap.createScaledBitmap(square, SCREEN, SCREEN, true)
    }

    fun decodeUriFrames(context: Context, uri: Uri, maxFrames: Int = 8): List<Bitmap> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                val drawable = ImageDecoder.decodeDrawable(src)
                if (drawable is AnimatedImageDrawable) {
                    val frames = mutableListOf<Bitmap>()
                    drawable.start()
                    for (i in 0 until maxFrames) {
                        val b = Bitmap.createBitmap(SCREEN, SCREEN, Bitmap.Config.ARGB_8888)
                        val c = Canvas(b)
                        drawable.setBounds(0, 0, SCREEN, SCREEN)
                        drawable.draw(c)
                        frames.add(b)
                        Thread.sleep(90)
                    }
                    drawable.stop()
                    return frames
                }
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)?.let { listOf(centerCrop360(it)) } ?: emptyList()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
