package app.keysagain.importer.common

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.keysagain.ui.Spacing
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Camera permission state with a request function; re-checks when the screen resumes (e.g. after Settings). */
class CameraPermission(val granted: Boolean, val request: () -> Unit, val deniedOnce: Boolean)

@Composable
fun rememberCameraPermission(): CameraPermission {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasCamera(context)) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) granted = hasCamera(context) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return CameraPermission(granted, { launcher.launch(Manifest.permission.CAMERA) }, denied)
}

private fun hasCamera(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** Explains why the camera is needed and asks; after a denial, points to system settings. */
@Composable
fun CameraPermissionCard(reason: String, permission: CameraPermission, selected: Boolean) {
    val context = LocalContext.current
    MessageCard("Camera access", reason) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton("Allow camera", selected, permission.request)
            if (permission.deniedOnce) {
                SecondaryButton("Open settings", false, {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                })
            }
        }
    }
}

/**
 * CameraX preview bound to the composition's lifecycle, plus any extra [useCases] (ImageCapture, ImageAnalysis).
 * [onError] receives a message when no suitable camera can be bound.
 */
@Composable
fun CameraPreview(
    lensFacing: Int,
    useCases: List<UseCase>,
    modifier: Modifier = Modifier,
    scaleType: PreviewView.ScaleType = PreviewView.ScaleType.FILL_CENTER,
    onError: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { this.scaleType = scaleType; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val bound = remember { arrayOfNulls<ProcessCameraProvider>(1) }
    AndroidView(factory = { previewView }, modifier = modifier)
    LaunchedEffect(lensFacing, useCases) {
        val provider = try { ProcessCameraProvider.awaitInstance(context) } catch (e: Exception) { onError("Camera unavailable: ${e.message}"); return@LaunchedEffect }
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        if (!provider.hasCamera(selector)) { onError(if (lensFacing == CameraSelector.LENS_FACING_FRONT) "No front camera on this device" else "No back camera on this device"); return@LaunchedEffect }
        val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(owner, selector, preview, *useCases.toTypedArray())
            bound[0] = provider
        } catch (e: Exception) {
            onError("Couldn't start the camera: ${e.message}")
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { bound[0]?.unbindAll() }
        }
    }
}

/** Takes a photo and returns it upright. */
suspend fun ImageCapture.capture(context: Context): Bitmap = suspendCancellableCoroutine { cont ->
    takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            try {
                val bmp = image.toBitmap()
                val rot = image.imageInfo.rotationDegrees
                val upright = if (rot == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
                cont.resume(upright)
            } catch (e: Exception) {
                cont.resumeWithException(e)
            } finally {
                image.close()
            }
        }

        override fun onError(exception: ImageCaptureException) { cont.resumeWithException(exception) }
    })
}
