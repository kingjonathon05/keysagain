package app.keysagain.importer.posture

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.keysagain.importer.common.AdaptivePanes
import app.keysagain.importer.common.CameraPermissionCard
import app.keysagain.importer.common.CameraPreview
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.rememberCameraPermission
import app.keysagain.importer.common.rememberKeyNavActions
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.LocalFeedbackColors
import app.keysagain.ui.NumericStyle
import java.util.concurrent.Executors

@Composable
fun PostureScreen(nav: AppNavigator) {
    val context = LocalContext.current
    val permission = rememberCameraPermission()
    var posture by remember { mutableStateOf(PostureState()) }
    var error by remember { mutableStateOf<String?>(null) }
    val tracker = remember { HandTracker(context.applicationContext) { posture = it } }
    val modelInstalled = remember { tracker.modelAvailable() }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
            .build()
    }
    DisposableEffect(permission.granted, modelInstalled) {
        if (permission.granted && modelInstalled) {
            error = tracker.start()
            analysis.setAnalyzer(executor, tracker)
        }
        onDispose {
            analysis.clearAnalyzer()
            tracker.stop()
        }
    }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    val actions: List<() -> Unit> = if (!permission.granted) listOf(permission.request) else emptyList()
    val sel = rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })

    AppScreen("Hand posture", onBack = nav::back) { pad ->
        AdaptivePanes(
            modifier = Modifier.padding(pad),
            primaryWeight = 0.6f,
            primary = {
                when {
                    !modelInstalled -> MessageCard(
                        "Hand tracking model missing",
                        "This build doesn't include MediaPipe's hand_landmarker.task. Run feature/importer/scripts/fetch_hand_model.sh " +
                            "and rebuild, or copy the file to the app's files/models/mediapipe folder.",
                        isError = true,
                    )
                    !permission.granted -> CameraPermissionCard(
                        "The front camera watches your hands while you play. Video never leaves the phone.", permission, sel == 0,
                    )
                    else -> Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                        CameraPreview(CameraSelector.LENS_FACING_FRONT, listOf(analysis), Modifier.fillMaxSize(), onError = { error = it })
                        LandmarkOverlay(tracker, Modifier.fillMaxSize())
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            },
            secondary = { PostureTips(posture, active = modelInstalled && permission.granted) },
        )
    }
}

@Composable
private fun ColumnScope.PostureTips(state: PostureState, active: Boolean) {
    Text("Set up", style = MaterialTheme.typography.titleMedium)
    Text(
        "Stand the phone on the music rest facing you, so both hands and wrists are in view from slightly above the keys. " +
            "Play something you know; tips appear when a habit shows up for a second or more.",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!active) return
    if (state.handsVisible == 0) {
        MessageCard("Looking for your hands", "Make sure the keyboard area is well lit and your hands are inside the frame.")
        return
    }
    HandTips("Left hand", state.leftIssues, state.handsVisible > 0)
    HandTips("Right hand", state.rightIssues, state.handsVisible > 0)
    Text("${state.fps} fps · ${state.handsVisible} hand${if (state.handsVisible == 1) "" else "s"} tracked", style = NumericStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun HandTips(label: String, issues: List<PostureIssue>, visible: Boolean) {
    if (!visible) return
    val fb = LocalFeedbackColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (issues.isEmpty()) {
            Text("$label: looks good", style = MaterialTheme.typography.titleSmall, color = fb.correct)
        } else {
            for (issue in issues) {
                Text("$label: ${issue.title}", style = MaterialTheme.typography.titleSmall, color = fb.late)
                Text(issue.tip, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * Draws the latest landmarks over the mirrored front-camera preview. Redraws every display frame from the tracker's
 * shared arrays (no allocation per frame); the preview uses FILL_CENTER, so the same centre-crop is applied here.
 */
@Composable
private fun LandmarkOverlay(tracker: HandTracker, modifier: Modifier) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tracker) {
        var seen = -1
        while (true) {
            withFrameNanos { }
            val v = tracker.version.get()
            if (v != seen) { seen = v; tick++ }
        }
    }
    val fb = LocalFeedbackColors.current
    val okColor = fb.correct
    val badColor = fb.late
    val boneColor = Color.White.copy(alpha = 0.8f)
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION") tick // read so the canvas redraws when a new frame lands
        val f = tracker.latest
        if (f.hands == 0) return@Canvas
        val imgW = f.imageWidth.toFloat(); val imgH = f.imageHeight.toFloat()
        val scale = maxOf(size.width / imgW, size.height / imgH)
        val dx = (size.width - imgW * scale) / 2f; val dy = (size.height - imgH * scale) / 2f
        for (h in 0 until f.hands) {
            val base = h * HandLandmark.COUNT * 3
            val color = if (f.issues[h] != 0) badColor else okColor
            drawHand(f.image, base, imgW, imgH, scale, dx, dy, boneColor, color)
        }
    }
}

private fun DrawScope.drawHand(lm: FloatArray, base: Int, imgW: Float, imgH: Float, scale: Float, dx: Float, dy: Float, bone: Color, joint: Color) {
    val c = HandLandmark.CONNECTIONS
    var i = 0
    while (i < c.size) {
        val a = c[i]; val b = c[i + 1]
        // Front preview is mirrored, so flip x.
        val ax = size.width - (lm[base + a * 3] * imgW * scale + dx); val ay = lm[base + a * 3 + 1] * imgH * scale + dy
        val bx = size.width - (lm[base + b * 3] * imgW * scale + dx); val by = lm[base + b * 3 + 1] * imgH * scale + dy
        drawLine(bone, Offset(ax, ay), Offset(bx, by), strokeWidth = 3.dp.toPx())
        i += 2
    }
    val r = 4.dp.toPx()
    for (k in 0 until HandLandmark.COUNT) {
        val x = size.width - (lm[base + k * 3] * imgW * scale + dx); val y = lm[base + k * 3 + 1] * imgH * scale + dy
        drawCircle(joint, r, Offset(x, y))
    }
}
