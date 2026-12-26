// Ported from Marelle (https://github.com/druidikstorm/Marelle), Apache License 2.0.
// Rewritten in Kotlin for Mihon. Model: forkger/manga-panel-rfdetr (see assets/panels/NOTICE).
package org.koitharu.kotatsu.reader.ui.panel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.reader.ui.FastImageRegionDecoder
import android.graphics.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/** Finds the comic panels of a page image. Panels are returned in 0..1 page coordinates. */
object PanelDetector {

    private const val SIZE = 576
    private const val THRESHOLD = 0.4f
    private const val MODEL = "panels-rfdetr-medium-576.onnx"

    // One page at a time, so the model's memory use stays bounded
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)

    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null

    suspend fun detect(context: Context, uri: Uri, region: Rect?, rtl: Boolean): List<RectF> = withContext(dispatcher) {
        val image = FastImageRegionDecoder.openStream(uri)?.use { it.readBytes() } ?: return@withContext emptyList()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        var sample = 1
        while (bounds.outWidth > 0 && minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = BitmapFactory.decodeByteArray(image, 0, image.size, options)
            ?: BitmapDecoderCompat.decode(image.inputStream(), null, preferredConfig = Bitmap.Config.ARGB_8888)
                .also { sample = 1 }
        // With cropped borders the view shows only a part of the image
        if (region != null) {
            val left = (region.left / sample).coerceIn(0, bitmap.width - 1)
            val top = (region.top / sample).coerceIn(0, bitmap.height - 1)
            bitmap = Bitmap.createBitmap(
                bitmap,
                left,
                top,
                (region.width() / sample).coerceIn(1, bitmap.width - left),
                (region.height() / sample).coerceIn(1, bitmap.height - top),
            )
        }
        val width = bitmap.width
        val height = bitmap.height

        val spread = width.toFloat() / height > 1.15f
        val found = mutableListOf<RectF>()
        try {
            // The model learned single pages, so a double page is analysed half by half
            val halves = if (spread) 2 else 1
            for (i in 0 until halves) {
                ensureActive()
                val partWidth = bitmap.width / halves
                val part = Bitmap.createBitmap(bitmap, i * partWidth, 0, partWidth, bitmap.height)
                run(context, part).forEach {
                    found += RectF((i + it.left) / halves, it.top, (i + it.right) / halves, it.bottom)
                }
                if (part !== bitmap) part.recycle()
            }
        } finally {
            bitmap.recycle()
        }

        val panels = if (spread) PanelOrder.mergeAcrossFold(found) else found
        // No panel, or a single big one: a full page illustration
        val single = panels.singleOrNull()
        if (single != null && single.width() * single.height() >= 0.5f) {
            emptyList()
        } else {
            PanelOrder.sort(panels, spread, rtl)
        }
    }

    private fun run(context: Context, bitmap: Bitmap): List<RectF> {
        val scaled = Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== bitmap) scaled.recycle()

        val input = ByteBuffer.allocateDirect(12 * pixels.size).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (shift in intArrayOf(16, 8, 0)) {
            for (pixel in pixels) input.put(((pixel shr shift) and 0xFF).toFloat())
        }
        input.rewind()

        val shape = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
        OnnxTensor.createTensor(environment, input, shape).use { tensor ->
            open(context).run(mapOf("image" to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val first = (result.get(0).value as Array<Array<FloatArray>>)[0]

                @Suppress("UNCHECKED_CAST")
                val second = (result.get(1).value as Array<Array<FloatArray>>)[0]
                val boxes = if (first[0].size == 4) first else second
                val logits = if (first[0].size == 4) second else first

                return boxes.indices.mapNotNull { i ->
                    val confidence = 1f / (1f + exp(-logits[i][1]))
                    if (confidence < THRESHOLD) return@mapNotNull null
                    val (cx, cy, w, h) = boxes[i]
                    RectF(
                        (cx - w / 2).coerceIn(0f, 1f),
                        (cy - h / 2).coerceIn(0f, 1f),
                        (cx + w / 2).coerceIn(0f, 1f),
                        (cy + h / 2).coerceIn(0f, 1f),
                    )
                }
            }
        }
    }

    private fun open(context: Context): OrtSession {
        session?.let { return it }
        // Loading from a file avoids holding the 60 MB model on the Java heap
        val model = File(context.noBackupFilesDir, MODEL)
        if (!model.exists()) {
            val partial = File(model.path + ".tmp")
            context.assets.open("panels/$MODEL").use { input ->
                partial.outputStream().use { input.copyTo(it) }
            }
            check(partial.renameTo(model)) { "Could not copy the panel model" }
        }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()))
            addConfigEntry("session.intra_op.allow_spinning", "0")
        }
        return environment.createSession(model.path, options).also { session = it }
    }
}

