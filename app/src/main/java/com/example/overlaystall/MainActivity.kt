package com.example.overlaystall

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong

/**
 * Shows an OverlayEffect that never draws again once the first camera frame of a session arrives
 * before the effect's output surface.
 *
 * "Bind" binds Preview + ImageCapture with the effect. "Bind, then block main thread" does the
 * same and then keeps the main thread busy for [BLOCK_MILLIS], as any app might with heavy UI
 * work. CameraX hands the effect its output surface through the main thread, so the camera's
 * first frame gets there first, SurfaceProcessorImpl.onFrameAvailable() returns without
 * updateTexImage(), and SurfaceTexture never announces another frame.
 *
 * The two counters tell the states apart: camera frames (a session CaptureCallback) keep rising
 * while effect draws (the draw listener) stay at 0 (now and then at 1), and the preview stays
 * empty or frozen.
 */
class MainActivity : ComponentActivity() {

    private val cameraFrames = AtomicLong()
    private val effectDraws = AtomicLong()
    private var binds = 0
    private var blocked = false

    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private val mainHandler = Handler(Looper.getMainLooper())

    private val effectThread = HandlerThread("OverlayEffect").apply { start() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW
        textSize = 64f
    }

    private val effect: OverlayEffect by lazy {
        OverlayEffect(
            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE or CameraEffect.IMAGE_CAPTURE,
            0, // No queue: each frame is drawn as it arrives.
            Handler(effectThread.looper),
        ) { error -> Log.e(TAG, "effect error", error) }.apply {
            setOnDrawListener { frame ->
                val draws = effectDraws.incrementAndGet()
                val canvas = frame.overlayCanvas
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                val crop = frame.cropRect
                canvas.drawText("overlay $draws", crop.left + 48f, crop.centerY().toFloat(), textPaint)
                true
            }
        }
    }

    private val askForCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bind(blockMainThread = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        previewView = PreviewView(this)
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            setPadding(32, 32, 32, 32)
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Button(context).apply {
                text = "Bind"
                setOnClickListener { bind(blockMainThread = false) }
            })
            addView(Button(context).apply {
                text = "Bind, then block main thread"
                setOnClickListener { bind(blockMainThread = true) }
            })
        }
        setContentView(
            FrameLayout(this).apply {
                fitsSystemWindows = true
                addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
                addView(buttons, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            }
        )
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            bind(blockMainThread = false)
        } else {
            askForCamera.launch(Manifest.permission.CAMERA)
        }
        showCounts()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bind(blockMainThread: Boolean) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            provider.unbindAll()

            val previewBuilder = Preview.Builder()
            Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        cameraFrames.incrementAndGet()
                    }
                }
            )
            val preview = previewBuilder.build().apply { surfaceProvider = previewView.surfaceProvider }
            val useCases = UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(ImageCapture.Builder().build())
                .addEffect(effect)
                .build()

            cameraFrames.set(0)
            effectDraws.set(0)
            lastDraws = 0
            framesAtLastDraw = 0
            binds++
            blocked = blockMainThread
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, useCases)
            Log.i(TAG, "bind $binds, block main thread: $blockMainThread")
            if (blockMainThread) {
                // Stands in for any heavy main-thread work while the camera session starts.
                Thread.sleep(BLOCK_MILLIS)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showCounts() {
        val frames = cameraFrames.get()
        val draws = effectDraws.get()
        if (draws != lastDraws) {
            lastDraws = draws
            framesAtLastDraw = frames
        }
        // A second of camera frames with no new draw. Usually no frame is ever drawn; now and then
        // one is, before the output surface is replaced.
        val stalled = frames - framesAtLastDraw >= 30
        status.text = buildString {
            append("Bind $binds").append(if (blocked) " (main thread blocked ${BLOCK_MILLIS} ms)" else "")
            append("\nCamera frames: $frames\nEffect draws: $draws")
            if (stalled) append("\nSTALLED: the camera streams, the effect has stopped drawing")
        }
        if (frames > 0 && frames / 30 != lastLogged) {
            lastLogged = frames / 30
            Log.i(TAG, "bind $binds blocked=$blocked cameraFrames=$frames effectDraws=$draws stalled=$stalled")
        }
        mainHandler.postDelayed(::showCounts, 250)
    }

    private var lastLogged = -1L
    private var lastDraws = 0L
    private var framesAtLastDraw = 0L

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "OverlayStall"
        const val BLOCK_MILLIS = 1_000L
    }
}
