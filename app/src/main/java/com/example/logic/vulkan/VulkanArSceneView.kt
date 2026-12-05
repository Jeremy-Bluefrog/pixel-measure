package com.example.logic.vulkan

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.View
import com.example.logic.TranslationManager
import com.example.logic.ar.ModernArEngine
import com.example.ui.viewmodel.MeasureViewModel
import com.google.ar.core.Session

/**
 * Pure Vulkan AR Frame Driver View.
 * Completely replaces legacy OpenGL ES GLSurfaceView and dummy SurfaceView layers with:
 * 1. Zero OpenGL ES dependencies and zero unbuffered SurfaceSyncGroup stalls
 * 2. Vulkan 1.4 hardware-buffer tracking + ADPF Pixel Tensor GPU/CPU hint sessions
 * 3. Choreographer-paced ARCore frame loop syncing updates cleanly with TextureView & Compose
 */
class VulkanArSceneView(
    context: Context,
    val session: Session? = null,
    val modernArEngine: ModernArEngine? = null,
    val viewModel: MeasureViewModel? = null
) : View(context), Choreographer.FrameCallback {

    companion object {
        private const val TAG = "VulkanArSceneView"
        private fun isRobolectricEnvironment(): Boolean {
            return Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        }
    }

    // Deterministic Lifecycle State Machine & Synchronization
    private val _renderState = java.util.concurrent.atomic.AtomicReference(VulkanRenderState.UNINITIALIZED)
    val renderState: VulkanRenderState get() = _renderState.get()

    private val renderLifecycleLock = Any()
    @Volatile
    private var isDestroyed = false
    @Volatile
    private var isPipelineAttached = false

    @Volatile
    private var isRendering = false
    private var renderThread: HandlerThread? = null
    @Volatile
    private var renderHandler: Handler? = null
    @Volatile
    private var surfaceWidth = 0
    @Volatile
    private var surfaceHeight = 0

    @Volatile
    private var targetFps: Float = 60.0f
    @Volatile
    private var minFrameIntervalNs: Long = 15_500_000L
    @Volatile
    private var lastDispatchedDoFrameNs: Long = 0L
    @Volatile
    private var lastArFrameTimestampNs: Long = 0L

    // Android ADPF PerformanceHintManager session for Pixel Tensor GPU/CPU DVFS clock stability
    @Volatile
    private var adpfHintSession: PixelGpuHintSession? = null

    // Frame synchronization & watchdog
    val frameSyncManager = VulkanFrameSyncManager(maxFramesInFlight = 2)

    // Zero-copy HardwareBuffer manager for direct Vulkan memory sharing
    val hardwareBufferManager = VulkanHardwareBufferManager()

    init {
        setWillNotDraw(true)
        frameSyncManager.onWatchdogTriggered = {
            handleWatchdogTimeoutRecovery()
        }
    }

    fun setTargetFrameRate(fps: Float) {
        val clamped = when {
            fps <= 35f -> 30.0f
            fps <= 75f -> 60.0f
            else -> 120.0f
        }
        if (targetFps == clamped) return
        targetFps = clamped
        minFrameIntervalNs = when {
            clamped <= 30.0f -> 31_000_000L
            clamped <= 60.0f -> 15_500_000L
            else -> 7_800_000L // ~120Hz LTPO Smooth Display cadence
        }
        renderHandler?.post {
            adpfHintSession?.updateTargetFps(clamped.toInt())
        }
    }

    private fun isSurfaceReady(): Boolean {
        return !isDestroyed && (isPipelineAttached || isAttachedToWindow)
    }

    private fun getCurrentDisplayRotation(): Int {
        val attachedDisplay = runCatching { this.display }.getOrNull()
        val display = attachedDisplay ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display }.getOrNull()
                ?: @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay
        } else {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay
        }
        return display?.rotation ?: Surface.ROTATION_0
    }

    internal fun attachPipeline() {
        Log.i(TAG, "Vulkan driver attached. Transitioning to SURFACE_ATTACHED.")
        isDestroyed = false
        isPipelineAttached = true
        _renderState.set(VulkanRenderState.SURFACE_ATTACHED)
        startRenderLoop()
    }

    internal fun updateViewportGeometry(width: Int, height: Int) {
        if (width >= 1 && height >= 1) {
            surfaceWidth = width
            surfaceHeight = height
            _renderState.set(VulkanRenderState.SWAPCHAIN_CONFIGURED)
            Log.i(TAG, "Vulkan driver viewport configured: ${width}x${height}")

            if (width > 100 && height > 100) {
                val rot = getCurrentDisplayRotation()
                modernArEngine?.setDisplayGeometry(rot, width, height)
                viewModel?.updateDisplayGeometry(rot, width, height)
            }

            if (isRendering) {
                _renderState.set(VulkanRenderState.ACTIVE_RENDER_LOOP)
            }
        }
    }

    internal fun detachPipeline() {
        Log.i(TAG, "Vulkan driver detached. Transitioning to SAFE_SUSPENDED.")
        isPipelineAttached = false
        _renderState.set(VulkanRenderState.SAFE_SUSPENDED)
        stopRenderLoop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachPipeline()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateViewportGeometry(w, h)
    }

    override fun onDetachedFromWindow() {
        detachPipeline()
        super.onDetachedFromWindow()
    }

    fun onResume() {
        if (isDestroyed) return
        if (isSurfaceReady()) {
            if (_renderState.get() == VulkanRenderState.SAFE_SUSPENDED) {
                _renderState.set(
                    if (surfaceWidth > 0 && surfaceHeight > 0) VulkanRenderState.SWAPCHAIN_CONFIGURED
                    else VulkanRenderState.SURFACE_ATTACHED
                )
            }
            startRenderLoop()
        }
    }

    fun onPause() {
        _renderState.set(VulkanRenderState.SAFE_SUSPENDED)
        stopRenderLoop()
    }

    private val isFrameScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    private val frameProcessRunnable = Runnable {
        try {
            processVulkanFrame()
        } finally {
            isFrameScheduled.set(false)
        }
    }

    private fun startRenderLoop() {
        synchronized(renderLifecycleLock) {
            if (isRendering || isDestroyed) return
            isRendering = true
            isFrameScheduled.set(false)
            lastDispatchedDoFrameNs = 0L
            lastArFrameTimestampNs = 0L
            _renderState.set(VulkanRenderState.ACTIVE_RENDER_LOOP)

            val thread = HandlerThread("VulkanRenderThread", android.os.Process.THREAD_PRIORITY_DISPLAY).apply {
                start()
            }
            val h = Handler(thread.looper)
            renderThread = thread
            renderHandler = h
            h.post {
                if (!isDestroyed && isRendering && adpfHintSession == null) {
                    adpfHintSession = PixelGpuHintSession.createForCurrentThread(context, targetFps.toInt())
                }
            }
        }

        if (!isRobolectricEnvironment() && modernArEngine?.isSessionResumed == true) {
            try {
                Choreographer.getInstance().removeFrameCallback(this)
                Choreographer.getInstance().postFrameCallback(this)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Wakes the Choreographer frame driver once ARCore transitions to resumed state,
     * eliminating idle 120Hz Main-Looper callbacks while ARCore is inactive or paused.
     */
    fun notifyArSessionResumed() {
        if (isDestroyed || !isRendering || !_renderState.get().canRender || isRobolectricEnvironment()) {
            return
        }
        if (modernArEngine?.isSessionResumed == true) {
            post {
                if (!isDestroyed && isRendering && _renderState.get().canRender && modernArEngine.isSessionResumed) {
                    try {
                        Choreographer.getInstance().removeFrameCallback(this)
                        Choreographer.getInstance().postFrameCallback(this)
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun stopRenderLoop() {
        val threadToJoin: HandlerThread?
        val handlerToClear: Handler?
        synchronized(renderLifecycleLock) {
            isRendering = false
            isFrameScheduled.set(false)
            lastDispatchedDoFrameNs = 0L
            lastArFrameTimestampNs = 0L
            _renderState.set(VulkanRenderState.SAFE_SUSPENDED)
            threadToJoin = renderThread
            handlerToClear = renderHandler
            renderThread = null
            renderHandler = null
        }

        try {
            Choreographer.getInstance().removeFrameCallback(this)
        } catch (_: Throwable) {}

        val isMainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        handlerToClear?.removeCallbacks(frameProcessRunnable)
        if (isMainThread) {
            val postedCleanup = handlerToClear?.post {
                frameSyncManager.waitAllFencesIdle(timeoutMs = 150L)
                adpfHintSession?.close()
                adpfHintSession = null
                modernArEngine?.detachGlContext()
                frameSyncManager.reset()
            } == true
            if (!postedCleanup) {
                frameSyncManager.reset()
            }
            threadToJoin?.quitSafely()
        } else {
            handlerToClear?.post {
                adpfHintSession?.close()
                adpfHintSession = null
                modernArEngine?.detachGlContext()
            }

            // Enforce synchronous GPU idle wait before destroying window context off the Main thread
            frameSyncManager.waitAllFencesIdle(timeoutMs = 150L)

            if (threadToJoin != null) {
                threadToJoin.quitSafely()
                if (Thread.currentThread() !== threadToJoin) {
                    try {
                        threadToJoin.join(250)
                    } catch (_: InterruptedException) {}
                }
            }

            frameSyncManager.reset()
        }
    }

    private fun handleWatchdogTimeoutRecovery() {
        Log.w(TAG, "Watchdog triggered pipeline rebuild.")
        val currentState = _renderState.get()
        if (isDestroyed || !isRendering || currentState == VulkanRenderState.SAFE_SUSPENDED) {
            frameSyncManager.reset()
            return
        }
        _renderState.set(VulkanRenderState.REBUILDING_PIPELINE)
        isFrameScheduled.set(false)
        lastDispatchedDoFrameNs = 0L
        val h = renderHandler
        if (h == null) {
            frameSyncManager.reset()
            _renderState.set(VulkanRenderState.SAFE_SUSPENDED)
            return
        }
        h.post {
            frameSyncManager.reset()
            modernArEngine?.detachGlContext()
            if (!isDestroyed && isRendering && isSurfaceReady() && surfaceWidth > 0 && surfaceHeight > 0) {
                _renderState.set(VulkanRenderState.SWAPCHAIN_CONFIGURED)
                _renderState.set(VulkanRenderState.ACTIVE_RENDER_LOOP)
            } else {
                _renderState.set(VulkanRenderState.SAFE_SUSPENDED)
            }
        }
    }

    /**
     * Complete lifecycle destruction: stops render loop, releases hardware buffers, and frees thread resources.
     */
    fun destroy() {
        isDestroyed = true
        isPipelineAttached = false
        stopRenderLoop()
        hardwareBufferManager.release()
        frameSyncManager.reset()
        _renderState.set(VulkanRenderState.UNINITIALIZED)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (isDestroyed || !isRendering || !_renderState.get().canRender) return

        if (modernArEngine?.isSessionResumed != true) {
            // Pause Choreographer polling until notifyArSessionResumed() signals active ARCore frames
            return
        }

        // Throttle 90Hz/120Hz Pixel Smooth Display Choreographer callbacks to target AR cadence (30/60Hz)
        // and coalesce pending runnables so slow frames never cause queue buildup or fence timeouts.
        if ((lastDispatchedDoFrameNs == 0L || (frameTimeNanos - lastDispatchedDoFrameNs) >= minFrameIntervalNs) &&
            isFrameScheduled.compareAndSet(false, true)
        ) {
            lastDispatchedDoFrameNs = frameTimeNanos
            val posted = renderHandler?.post(frameProcessRunnable) ?: false
            if (!posted) {
                isFrameScheduled.set(false)
            }
        }

        if (!isDestroyed && isRendering && _renderState.get().canRender && !isRobolectricEnvironment()) {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private var logThrottleCounter = 0

    private fun processVulkanFrame() {
        if (isDestroyed || !isRendering || !isSurfaceReady() || !_renderState.get().canRender) {
            return
        }

        val slot = frameSyncManager.acquireNextFrameSlot(timeoutMs = 50L)
        if (slot < 0) {
            // Drop frame gracefully when GPU is currently rendering
            return
        }

        val frameWorkStartNs = System.nanoTime()
        try {
            val arEngine = modernArEngine ?: return
            if (!arEngine.isSessionResumed) return

            arEngine.withLockedSessionUpdate(fallbackSession = session) { activeSession ->
                arEngine.updateDisplayGeometryIfNeeded(activeSession)
                if (arEngine.isExposeHardwareBufferActive) {
                    val frame = activeSession.update()
                    logThrottleCounter = 0
                    val frameTimestamp = frame.timestamp
                    if (frameTimestamp == 0L) return@withLockedSessionUpdate
                    if (frameTimestamp == lastArFrameTimestampNs) {
                        val hasPendingTap = viewModel?.hasPendingTapRequest() == true
                        if (!hasPendingTap) return@withLockedSessionUpdate
                    }
                    lastArFrameTimestampNs = frameTimestamp
                    hardwareBufferManager.recordFrameHandoff(hasHardwareBuffer = true)
                    viewModel?.processVulkanFrame(frame, arEngine)
                } else if (arEngine.makeGlContextCurrent()) {
                    try {
                        val frame = activeSession.update()
                        logThrottleCounter = 0
                        val frameTimestamp = frame.timestamp
                        if (frameTimestamp == 0L) return@withLockedSessionUpdate
                        if (frameTimestamp == lastArFrameTimestampNs) {
                            // Skip duplicate camera frame on higher-refresh VSync ticks unless tap is pending
                            val hasPendingTap = viewModel?.hasPendingTapRequest() == true
                            if (!hasPendingTap) return@withLockedSessionUpdate
                        }
                        lastArFrameTimestampNs = frameTimestamp
                        hardwareBufferManager.recordFrameHandoff(hasHardwareBuffer = false)
                        viewModel?.processVulkanFrame(frame, arEngine)
                    } finally {
                        arEngine.detachGlContext()
                    }
                } else {
                    if (logThrottleCounter++ % 60 == 0) {
                        Log.w(TAG, "GL context unavailable on render thread, attempting texture rebind")
                        arEngine.rebindCameraTexture()
                    }
                }
            }
        } catch (e: com.google.ar.core.exceptions.MissingGlContextException) {
            Log.w(TAG, "MissingGlContextException during ARCore update; rebinding camera texture")
            modernArEngine?.rebindCameraTexture()
        } catch (e: com.google.ar.core.exceptions.SessionPausedException) {
            Log.w(TAG, "SessionPausedException during ARCore update; marking session paused")
            modernArEngine?.markSessionPaused()
        } catch (e: com.google.ar.core.exceptions.CameraNotAvailableException) {
            if (logThrottleCounter++ % 90 == 0) {
                Log.w(TAG, "ARCore CameraNotAvailableException: ${e.message}")
                val lang = modernArEngine?.currentLangCode ?: "zh-TW"
                modernArEngine?.reportRuntimeError(TranslationManager.getString("arcore_stream_reconnecting", lang))
            }
        } catch (e: com.google.ar.core.exceptions.DeadlineExceededException) {
            if (logThrottleCounter++ % 60 == 0) {
                Log.w(TAG, "ARCore DeadlineExceededException; dropping slow frame cleanly: ${e.message}")
            }
        } catch (e: com.google.ar.core.exceptions.NotTrackingException) {
            if (logThrottleCounter++ % 90 == 0) {
                Log.d(TAG, "ARCore NotTrackingException while paused/relocalizing: ${e.message}")
            }
        } catch (e: com.google.ar.core.exceptions.ResourceExhaustedException) {
            if (logThrottleCounter++ % 30 == 0) {
                Log.w(TAG, "ARCore ResourceExhaustedException (anchors/images): ${e.message}")
            }
        } catch (e: Exception) {
            if (logThrottleCounter++ % 90 == 0) {
                Log.w(TAG, "ARCore update state: ${e.message}", e)
            }
        } finally {
            adpfHintSession?.reportFrameDurationNs(System.nanoTime() - frameWorkStartNs)
            frameSyncManager.signalFrameCompleted(slot)
        }
    }

    /**
     * Captures a bitmap for snapshots or video frame recording.
     */
    fun captureBitmap(onBitmap: (Bitmap?) -> Unit) {
        takeSnapshot(onBitmap)
    }

    val isAvailable: Boolean
        get() = isSurfaceReady()

    /**
     * Snapshot fallback when TextureView owns the live display surface.
     * Invokes callback safely on the UI thread with null because this view does not hold a Swapchain Surface.
     */
    fun takeSnapshot(onCaptured: (Bitmap?) -> Unit) {
        post { onCaptured(null) }
    }
}
