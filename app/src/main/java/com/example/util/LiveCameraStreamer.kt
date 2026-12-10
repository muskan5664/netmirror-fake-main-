package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LiveCameraStreamer(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onFrameReady: (String, () -> Unit) -> Unit
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var cameraExecutor: ExecutorService? = null
    private var lastFrameTimestamp = 0L
    private val isStreaming = AtomicBoolean(false)
    private val isUploading = AtomicBoolean(false)

    fun startStreaming(lensFacing: String, torchOn: Boolean) {
        stopStreaming()

        isStreaming.set(true)
        isUploading.set(false)
        cameraExecutor = Executors.newSingleThreadExecutor()

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                val selector = if (lensFacing == "FRONT") {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(320, 240))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(cameraExecutor!!) { imageProxy ->
                    val currentTime = System.currentTimeMillis()
                    // Allow up to ~8-10 fps (>= 110ms) AND ensure previous upload is completed
                    if (isStreaming.get() &&
                        currentTime - lastFrameTimestamp >= 110L &&
                        isUploading.compareAndSet(false, true)
                    ) {
                        try {
                            val bitmap = imageProxy.toBitmap()
                            val rotationDegrees = imageProxy.imageInfo.rotationDegrees
                            val processedBitmap = if (rotationDegrees != 0) {
                                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                                if (rotated != bitmap) {
                                    bitmap.recycle()
                                }
                                rotated
                            } else {
                                bitmap
                            }

                            val outputStream = ByteArrayOutputStream(12288)
                            // JPEG quality 50 gives crisp image at ~7-10 KB
                            processedBitmap.compress(Bitmap.CompressFormat.JPEG, 50, outputStream)
                            processedBitmap.recycle()

                            val base64 = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                            lastFrameTimestamp = System.currentTimeMillis()

                            onFrameReady(base64) {
                                isUploading.set(false)
                            }
                        } catch (e: Exception) {
                            Log.e("LiveCameraStreamer", "Error encoding frame", e)
                            isUploading.set(false)
                        }
                    }
                    imageProxy.close()
                }

                cameraProvider?.unbindAll()
                camera = cameraProvider?.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    imageAnalysis
                )

                // Torch control if available
                if (camera?.cameraInfo?.hasFlashUnit() == true) {
                    camera?.cameraControl?.enableTorch(torchOn)
                }

            } catch (e: Exception) {
                Log.e("LiveCameraStreamer", "Failed to bind camera use cases", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun setTorch(enabled: Boolean) {
        try {
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                camera?.cameraControl?.enableTorch(enabled)
            }
        } catch (e: Exception) {
            Log.e("LiveCameraStreamer", "Failed to set torch", e)
        }
    }

    fun stopStreaming() {
        isStreaming.set(false)
        isUploading.set(false)
        try {
            camera?.cameraControl?.enableTorch(false)
            cameraProvider?.unbindAll()
            cameraProvider = null
            camera = null
            cameraExecutor?.shutdown()
            cameraExecutor = null
        } catch (e: Exception) {
            Log.e("LiveCameraStreamer", "Error stopping camera stream", e)
        }
    }
}
