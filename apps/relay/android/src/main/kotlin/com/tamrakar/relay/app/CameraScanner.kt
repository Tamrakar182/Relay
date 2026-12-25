package com.tamrakar.relay.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

/** Reads QR codes with the camera. Pictures are only looked at, never kept. */
@Composable
fun CameraScanner(modifier: Modifier, found: (String) -> Unit) {
    val context = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    if (allowed) return Camera(modifier, found)
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(20.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Relay needs the camera to scan a code. You can also paste one below.")
        TextButton({ ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
        // Android stops asking after two refusals.
        TextButton({
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }) { Text("Open settings") }
    }
}

@Composable
private fun Camera(modifier: Modifier, found: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val report by rememberUpdatedState(found)
    var broken by remember { mutableStateOf(false) }
    val controller = remember { LifecycleCameraController(context) }
    DisposableEffect(controller, owner) {
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        // Invitations are long, so their codes are fine-grained.
        controller.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        controller.setImageAnalysisAnalyzer(worker) { image ->
            val text = image.use {
                val plane = it.planes[0]
                // The last row may come without its padding.
                val luma = ByteArray(plane.rowStride * it.height)
                plane.buffer.get(luma, 0, minOf(luma.size, plane.buffer.remaining()))
                readQr(luma, plane.rowStride, it.width, it.height)
            }
            if (text != null) main.execute { report(text) }
        }
        controller.initializationFuture.addListener({
            try {
                if (!controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
                controller.bindToLifecycle(owner)
                // Phones can't focus up close, so a code on a screen would look
                // small. Has no effect on cameras that can't zoom.
                controller.setZoomRatio(2f)
            } catch (_: Exception) {
                broken = true // no camera, or it's in use
            }
        }, main)
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            worker.shutdown()
        }
    }
    if (broken) Text("The camera can't be used now. Paste the code below.", modifier.padding(20.dp))
    else AndroidView({ PreviewView(it).apply { this.controller = controller; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }, modifier)
}
