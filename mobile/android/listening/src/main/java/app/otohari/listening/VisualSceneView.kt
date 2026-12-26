package app.otohari.listening

import android.content.Context
import android.content.res.AssetManager
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import app.otohari.core.VisualPalette
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** TextureView keeps the visual in the artwork tile's transform and gesture stack. */
internal class VisualSceneView(
    context: Context, private val scene: Int,
    private val onReady: () -> Unit, private val onFailure: () -> Unit
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var output: SceneOutput? = null
    private var latest: SceneFrame? = null
    private var ready = false

    init {
        isOpaque = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    fun present(frame: LiveVisualFrame, palette: VisualPalette, accent: Int) {
        latest = SceneFrame(frame, palette, accent, width, height).also { output?.submit(it) }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        output = SceneOutput(context.assets, texture, scene) {
            post { if (surfaceTexture === texture) onFailure() }
        }
        onSurfaceTextureSizeChanged(texture, width, height)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        latest?.let { output?.submit(it.copy(width = width, height = height)) }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!ready) {
            ready = true
            onReady()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val active = output ?: return true
        output = null
        ready = false
        active.close()
        return false // The worker releases the texture after unbinding the EGL window.
    }
}

internal data class SceneFrame(
    val frame: LiveVisualFrame, val palette: VisualPalette, val accent: Int,
    val width: Int, val height: Int
) {
    /** The renderer fills dimensions, presentation interval and feedback availability. */
    fun writeTo(u: FloatArray) {
        u[2] = frame.time
        u[4] = frame.bass
        u[5] = frame.mid
        u[6] = frame.treble
        u[7] = frame.energy
        u[8] = frame.beatPulse
        u[9] = frame.centroid
        u[10] = if (palette == VisualPalette.Auto) 0f else 1f
        frame.bands.copyInto(u, 12)
        frame.heldBands.copyInto(u, 32)
        fun rgb(offset: Int, color: Int) {
            u[offset] = (color ushr 16 and 255) / 255f
            u[offset + 1] = (color ushr 8 and 255) / 255f
            u[offset + 2] = (color and 255) / 255f
        }
        rgb(20, palette.primaryArgb ?: accent)
        u[23] = if (frame.reducedMotion) 1f else 0f
        rgb(24, palette.secondaryArgb ?: accent)
        rgb(28, palette.glowArgb ?: accent)
    }
}

private class SceneOutput(
    private val assets: AssetManager, private val texture: SurfaceTexture,
    private val scene: Int, private val failed: () -> Unit
) {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "OtoHari visual") }
    private val pending = AtomicReference<SceneFrame?>()
    private val renderer = VisualSceneRenderer()
    private val uniforms = FloatArray(40)
    private var window: Surface? = null
    @Volatile private var unavailable = false

    // Called from the UI thread. Coalesce frames instead of piling up work when
    // the renderer is busy. No timer or continuous repaint while playback is idle.
    fun submit(frame: SceneFrame) {
        if (unavailable || frame.width <= 0 || frame.height <= 0) return
        if (pending.getAndSet(frame) == null) executor.execute(::render)
    }

    private fun render() {
        val frame = pending.getAndSet(null) ?: return
        if (unavailable) return
        try {
            if (window == null) {
                val shader = assets.open("visuals/scenes.glsl").bufferedReader().use { it.readText() }
                val surface = Surface(texture)
                window = surface
                renderer.open(surface, scene, shader)
            }
            frame.writeTo(uniforms)
            renderer.draw(frame.width, frame.height, uniforms)
        } catch (_: Exception) {
            // Driver, context or shader failure falls back to Canvas, without
            // interrupting playback or exposing any media to the renderer.
            unavailable = true
            failed()
        }
    }

    fun close() {
        pending.set(null)
        executor.execute {
            renderer.close()
            window?.release()
            texture.release()
        }
        executor.shutdown()
    }
}
