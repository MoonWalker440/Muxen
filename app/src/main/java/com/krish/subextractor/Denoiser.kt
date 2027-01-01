// SPDX-License-Identifier: GPL-2.0-or-later
// The DeepFilterNet3 networks on ONNX Runtime; the signal work is in core/Denoise.kt.
package com.krish.subextractor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.krish.subextractor.core.NoiseAnswer
import com.krish.subextractor.core.NoiseNet
import java.nio.FloatBuffer

class Denoiser(context: Context) : NoiseNet, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceAtMost(4))
    }
    private val assets = context.assets
    private val encoder = session("enc")
    private val maskNet = session("erb_dec")
    private val tapNet = session("df_dec")

    private fun session(name: String) =
        env.createSession(assets.open("models/dfn3/$name.onnx").use { it.readBytes() }, options)

    private fun tensor(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun OrtSession.Result.value(name: String) = get(name).get() as OnnxTensor

    private fun OnnxTensor.floats(): FloatArray {
        val buffer = floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    override fun run(bands: FloatArray, low: FloatArray, frames: Int): NoiseAnswer {
        val t = frames.toLong()
        tensor(bands, 1, 1, t, 32).use { erb ->
            tensor(low, 1, 2, t, 96).use { spec ->
                encoder.run(mapOf("feat_erb" to erb, "feat_spec" to spec)).use { first ->
                    val shared = listOf("emb", "e3", "e2", "e1", "e0").associateWith { first.value(it) }
                    val mask = maskNet.run(shared).use { it.value("m").floats() }
                    val taps = tapNet.run(mapOf("emb" to first.value("emb"), "c0" to first.value("c0")))
                        .use { it.value("coefs").floats() }
                    return NoiseAnswer(mask, taps, first.value("lsnr").floats())
                }
            }
        }
    }

    override fun close() {
        encoder.close()
        maskNet.close()
        tapNet.close()
        options.close()
    }
}
