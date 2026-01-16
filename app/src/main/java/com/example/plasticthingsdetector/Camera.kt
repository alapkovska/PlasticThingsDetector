package com.example.plasticthingsdetector

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.plasticthingsdetector.data.AppDB
import com.example.plasticthingsdetector.data.ObjectDetectionEntity
import com.example.plasticthingsdetector.ML.ObjectDetector
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private fun ImageProxy.toYoloBitmap(): Bitmap {
    val yBuffer = planes[0].buffer
    val vuBuffer = planes[2].buffer
    val ySize = yBuffer.remaining()
    val vuSize = vuBuffer.remaining()
    val nv21 = ByteArray(ySize + vuSize)
    yBuffer.get(nv21, 0, ySize)
    vuBuffer.get(nv21, ySize, vuSize)
    val yuvImage = android.graphics.YuvImage(nv21, android.graphics.ImageFormat.NV21, width, height, null)
    val out = java.io.ByteArrayOutputStream()
    yuvImage.compressToJpeg(android.graphics.Rect(0, 0, width, height), 100, out)
    val imageBytes = out.toByteArray()
    return android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
}

@Composable
fun CameraS() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply {
        scaleType = PreviewView.ScaleType.FILL_CENTER
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE  // Fixes black/flash
    } }
    val detector = remember { ObjectDetector(context) }
    val database = remember { AppDB.getDatabase(context) }

    var detections by remember { mutableStateOf<List<ObjectDetector.Detection>>(emptyList()) }
    var hasPermission by remember { mutableStateOf(false) }
    val executor: ExecutorService = remember { Executors.newSingleThreadExecutor() }

    // Proper permission launcher (waits for result)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasPermission = isGranted
        if (isGranted) {
            Log.d("CameraS", "Permission granted - binding camera")
        } else {
            Log.e("CameraS", "Permission denied - cannot use camera")
        }
    }

    // Request permission on compose
    LaunchedEffect(Unit) {
        when {
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> {
                hasPermission = true
            }
            else -> {
                launcher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    // Bind only if permission granted
    LaunchedEffect(hasPermission) {
        if (!hasPermission) return@LaunchedEffect

        val cameraProviderFuture: ListenableFuture<ProcessCameraProvider> = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            Log.d("CameraS", "Camera provider ready")

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            imageAnalysis.setAnalyzer(executor) { imageProxy ->
                try {
                    val bitmap = imageProxy.toYoloBitmap()
                    val results = detector.detect(bitmap)
                    Log.d("CameraS", "Detections: ${results.groupBy { it.label }.mapValues { it.value.size }}")

                    if (results.isNotEmpty()) {
                        detections = results

                        CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob()).launch {
                            results.forEach { det ->
                                if (det.confidence > 0.5f) {
                                    database.ObjectDetectionDao().insertDetection(
                                        ObjectDetectionEntity(
                                            timestamp = System.currentTimeMillis(),
                                            label = det.label,        // ← no labels.txt
                                            confidence = det.confidence
                                        )
                                    )
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("CameraS", "Analyzer error: ${e.message}")
                    e.printStackTrace()
                } finally {
                    imageProxy.close()
                }
            }

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalysis
                )
                Log.d("CameraS", "Camera bound successfully")
            } catch (e: Exception) {
                Log.e("CameraS", "Bind failed: ${e.message}")
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        if (!hasPermission) {
            // Show permission denied message
            androidx.compose.material3.Text(
                text = "Camera permission required",
                modifier = Modifier.fillMaxSize(),
                color = Color.Red
            )
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val inputSize = 640f
            val scaleX = size.width / inputSize
            val scaleY = size.height / inputSize

            detections.forEach { det ->

                val cx = det.x * inputSize
                val cy = det.y * inputSize
                val w  = det.width * inputSize
                val h  = det.height * inputSize

                val left = (cx - w / 2f) * scaleX
                val top  = (cy - h / 2f) * scaleY

                drawRect(
                    color = when (det.label) {
                        "Bag" -> Color.Green
                        "Bottle" -> Color.Blue
                        "Cup" -> Color.Yellow
                        else -> Color.White
                    },
                    topLeft = Offset(left, top),
                    size = Size(w * scaleX, h * scaleY),
                    style = Stroke(width = 5f)
                )
            }
        }
    }
}