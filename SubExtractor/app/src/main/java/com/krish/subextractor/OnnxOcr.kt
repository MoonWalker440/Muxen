package com.krish.subextractor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.krish.subextractor.core.*
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt

/** PaddleOCR detection and recognition models running on the phone with ONNX Runtime. */
class OnnxOcr(context: Context) : Ocr, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceAtMost(4))
    }
    private val assets = context.assets
    private val det = session("models/det/inference.onnx")
    private val main = Recognizer("rec_cjk") // Chinese, Japanese, English
    private val korean = Recognizer("rec_ko")
    private val reader = AutoReader(main::read, korean::read)

    private fun session(path: String) = env.createSession(assets.open(path).use { it.readBytes() }, options)

    override fun detect(frame: RgbImage): List<Box> {
        val scale = minOf(1f, 960f / maxOf(frame.width, frame.height))
        fun side(v: Int) = maxOf(2, (v * scale / 32).roundToInt()) * 32
        val w = side(frame.width)
        val h = side(frame.height)
        val input = tensor(frame.resize(w, h), w, MEAN, STD)
        val prob = run(det, input, w, h) { data, _ -> data }
        val sx = frame.width.toFloat() / w
        val sy = frame.height.toFloat() / h
        return boxesFromMap(prob, w, h).map {
            Box(
                (it.left * sx).toInt().coerceIn(0, frame.width - 1),
                (it.top * sy).toInt().coerceIn(0, frame.height - 1),
                ceil(it.right * sx).toInt().coerceIn(1, frame.width),
                ceil(it.bottom * sy).toInt().coerceIn(1, frame.height),
                it.score,
            )
        }.filter { it.width >= 8 && it.height >= 8 }
    }

    override fun recognize(line: RgbImage): Reading = reader.read(line)

    private inner class Recognizer(folder: String) {
        val model = session("models/$folder/inference.onnx")
        private val dictionary = parseDictionary(
            assets.open("models/$folder/inference.yml").bufferedReader().use { it.readText() },
        )

        fun read(line: RgbImage): Reading {
            val w = ceil(48f * line.width / line.height).toInt().coerceIn(8, 3200)
            val padded = maxOf(w, 320)
            val input = tensor(line.resize(w, 48), padded, HALF, HALF)
            return run(model, input, padded, 48) { data, shape ->
                ctcDecode(data, shape[1].toInt(), shape[2].toInt(), dictionary)
            }
        }
    }

    private class Input(val data: FloatArray)

    /** Planar BGR, normalised; columns past the image width stay zero. */
    private fun tensor(image: RgbImage, width: Int, mean: FloatArray, std: FloatArray): Input {
        val h = image.height
        val data = FloatArray(3 * width * h)
        for (y in 0 until h) for (x in 0 until image.width) {
            val p = image.pixels[y * image.width + x]
            val i = y * width + x
            data[i] = ((p and 255) / 255f - mean[0]) / std[0]
            data[width * h + i] = (((p shr 8) and 255) / 255f - mean[1]) / std[1]
            data[2 * width * h + i] = (((p shr 16) and 255) / 255f - mean[2]) / std[2]
        }
        return Input(data)
    }

    private fun <T> run(
        session: OrtSession, input: Input, width: Int, height: Int,
        read: (FloatArray, LongArray) -> T,
    ): T {
        val shape = longArrayOf(1, 3, height.toLong(), width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input.data), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output = result.get(0) as OnnxTensor
                val buffer = output.floatBuffer
                val values = FloatArray(buffer.remaining())
                buffer.get(values)
                return read(values, output.info.shape)
            }
        }
    }

    override fun close() {
        det.close()
        main.model.close()
        korean.model.close()
        options.close()
    }

    private companion object {
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
