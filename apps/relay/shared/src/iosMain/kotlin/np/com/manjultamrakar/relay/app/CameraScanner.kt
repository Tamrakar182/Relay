package np.com.manjultamrakar.relay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIView
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import kotlin.coroutines.resume

@Composable
internal fun CameraScanner(modifier: Modifier, found: (String) -> Unit) {
    var allowed by remember { mutableStateOf(AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) == AVAuthorizationStatusAuthorized) }
    LaunchedEffect(Unit) {
        if (!allowed) allowed = suspendCancellableCoroutine { waiting -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { waiting.resume(it) } }
    }
    if (!allowed) return Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(20.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Relay needs the camera to scan a code. You can also paste one below.")
        TextButton({ UIApplication.sharedApplication.openURL(NSURL(string = UIApplicationOpenSettingsURLString), emptyMap<Any?, Any>(), null) }) { Text("Open settings") }
    }
    val camera = remember { AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) }
    if (camera == null) return Text("The camera can't be used now. Paste the code below.", modifier.padding(20.dp))
    val report by rememberUpdatedState(found)
    UIKitView({ CameraView(camera) { report(it) } }, modifier, onRelease = { it.stop() })
}

@OptIn(ExperimentalForeignApi::class)
private class CameraView(camera: AVCaptureDevice, private val found: (String) -> Unit) : UIView(CGRectZero.readValue()), AVCaptureMetadataOutputObjectsDelegateProtocol {
    private val session = AVCaptureSession()
    private val picture = AVCaptureVideoPreviewLayer(session = session)
    private val worker = dispatch_queue_create("relay-camera", null)

    init {
        val input: AVCaptureInput? = AVCaptureDeviceInput.deviceInputWithDevice(camera, null)
        val output = AVCaptureMetadataOutput()
        if (input != null && session.canAddInput(input)) session.addInput(input)
        if (session.canAddOutput(output)) session.addOutput(output)
        output.setMetadataObjectsDelegate(this, dispatch_get_main_queue())
        if (AVMetadataObjectTypeQRCode in output.availableMetadataObjectTypes) output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        picture.videoGravity = AVLayerVideoGravityResizeAspectFill
        layer.addSublayer(picture)
        dispatch_async(worker) { session.startRunning() }
    }

    fun stop() = dispatch_async(worker) { session.stopRunning() }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        picture.frame = bounds
        CATransaction.commit()
    }

    override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
        didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(found)
    }
}
