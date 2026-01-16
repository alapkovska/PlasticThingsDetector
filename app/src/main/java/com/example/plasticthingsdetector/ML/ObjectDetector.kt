package com.example.plasticthingsdetector.ML

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.common.TensorProcessor
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import org.tensorflow.lite.InterpreterApi
import org.tensorflow.lite.InterpreterFactory

class ObjectDetector(private val context: Context) {

    private val interpreter: InterpreterApi = run {
        val model = FileUtil.loadMappedFile(context, "best_int8.tflite")
        InterpreterFactory().create(model, InterpreterApi.Options())
            ?: throw IllegalStateException("Neizdevās ielādēt best_int8.tflite – pārbaudi assets mapi!")
    }

    private lateinit var inputShape: IntArray
    private lateinit var outputShape: IntArray

    init {
        inputShape = interpreter.getInputTensor(0).shape()
        outputShape = interpreter.getOutputTensor(0).shape()

        Log.d("ObjectDetector", "Modelis veiksmīgi ielādēts")
        Log.d("ObjectDetector", "Input shape : ${inputShape.joinToString()}")
        Log.d("ObjectDetector", "Output shape: ${outputShape.joinToString()}")
    }

    private val classLabels: List<String> by lazy {
        FileUtil.loadLabels(context, "labels.txt")
    }

    fun detect(bitmap: Bitmap): List<Detection> {
        try {
            val inputHeight = inputShape[1]
            val inputWidth = inputShape[2]

            Log.d("ObjectDetector", "Mainām attēlu uz ${inputWidth}×${inputHeight}")

            val imageProcessor = ImageProcessor.Builder()
                .add(ResizeOp(inputHeight, inputWidth, ResizeOp.ResizeMethod.BILINEAR))
                .build()

            val tensorImage = TensorImage.fromBitmap(bitmap)
            val processedImage = imageProcessor.process(tensorImage)

            val normalizeProcessor = TensorProcessor.Builder()
                .add(NormalizeOp(0f, 255f))
                .build()
            val finalInput = normalizeProcessor.process(processedImage.tensorBuffer)

            val inputBuffer = TensorBuffer.createFixedSize(intArrayOf(1, inputHeight, inputWidth, 3), finalInput.dataType)
            inputBuffer.loadBuffer(finalInput.buffer)

            val outputBuffer = TensorBuffer.createFixedSize(outputShape, finalInput.dataType)

            interpreter.run(inputBuffer.buffer, outputBuffer.buffer.rewind())
            val outputArray = outputBuffer.floatArray

            val detections = mutableListOf<Detection>()

            when (outputShape.size) {
                3 -> {
                    val (batch, rows, cols) = outputShape
                    val transposed = cols <= 85
                    val numBoxes = if (transposed) rows else cols
                    val featureSize = if (transposed) cols else rows
                    val numClasses = if (featureSize > 4) featureSize - 4 else 1

                    Log.d("ObjectDetector", "Parsējam: $numBoxes kastes, transposed=$transposed, klases=$numClasses")

                    for (i in 0 until numBoxes) {
                        val idx = if (transposed) i * featureSize else i

                        val cx = if (transposed) outputArray[idx]     else outputArray[0 * numBoxes + i]
                        val cy = if (transposed) outputArray[idx + 1] else outputArray[1 * numBoxes + i]
                        val w  = if (transposed) outputArray[idx + 2] else outputArray[2 * numBoxes + i]
                        val h  = if (transposed) outputArray[idx + 3] else outputArray[3 * numBoxes + i]

                        var bestConf = 0f
                        var bestClass = 0

                        if (numClasses > 1) {
                            for (c in 0 until numClasses) {
                                val conf = if (transposed)
                                    outputArray[idx + 4 + c]
                                else
                                    outputArray[(4 + c) * numBoxes + i]
                                if (conf > bestConf) {
                                    bestConf = conf
                                    bestClass = c
                                }
                            }
                        } else {
                            bestConf = if (transposed) outputArray[idx + 4] else outputArray[4 * numBoxes + i]
                            bestClass = 0
                        }

                        if (bestConf > 0.5f && bestClass in classLabels.indices) {
                            detections.add(
                                Detection(
                                    x = cx,
                                    y = cy,
                                    width = w,
                                    height = h,
                                    label = classLabels[bestClass],
                                    confidence = bestConf
                                )
                            )
                        }
                    }
                }
                else -> Log.e("ObjectDetector", "Not expected output shape: ${outputShape.joinToString()}")
            }

            val summary = detections
                .groupBy { it.label }
                .map { (label, list) -> "$label=${list.size}" }
                .joinToString(", ")

            Log.d(
                "ObjectDetector",
                "Noteikti ${detections.size} objekti [$summary] (labākais: ${
                    detections.maxOfOrNull { it.confidence } ?: 0f
                })"
            )
            return detections

        } catch (e: Exception) {
            Log.e("ObjectDetector", "Kļūda noteikšanā: ${e.message}", e)
            e.printStackTrace()
            return emptyList()
        }
    }

    data class Detection(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val label: String,
        val confidence: Float
    )
}