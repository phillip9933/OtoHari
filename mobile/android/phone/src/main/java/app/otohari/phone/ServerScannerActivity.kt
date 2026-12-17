package app.otohari.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import app.otohari.listening.readQrImage
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Private, on-device reader. Only the calling screen decides what the payload means. */
class ServerScannerActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var camera: LifecycleCameraController? = null
    private lateinit var status: TextView
    private lateinit var view: PreviewView
    private var picking = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else unavailable()
    }
    private val image = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        lifecycleScope.launch {
            val code = uri?.let { withContext(Dispatchers.IO) {
                runCatching { readQrImage(contentResolver, it) }.getOrNull()
            } }
            picking = false
            if (code != null) deliver(code)
            else if (uri != null) status.setText(R.string.qr_image_error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val colors = intent.getIntArrayExtra("scannerColors")?.takeIf { it.size == 5 }
        val pad = (16 * resources.displayMetrics.density).toInt()
        fun command(primary: Boolean) = Button(this).apply {
            isAllCaps = false
            minHeight = 3 * pad
            if (colors != null) {
                setTextColor(if (primary) colors[3] else colors[1])
                backgroundTintList = android.content.res.ColorStateList.valueOf(if (primary) colors[2] else colors[4])
            }
        }
        status = TextView(this).apply {
            setTextColor(colors?.get(1) ?: Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setText(R.string.qr_instruction)
        }
        view = PreviewView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors?.get(0) ?: Color.BLACK)
            addView(status, MATCH_PARENT, WRAP_CONTENT)
            addView(view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(command(true).apply {
                setText(R.string.qr_open_image)
                setOnClickListener {
                    picking = true
                    try { image.launch(arrayOf("image/png", "image/jpeg")) }
                    catch (_: android.content.ActivityNotFoundException) {
                        picking = false
                        status.setText(R.string.qr_no_picker)
                    }
                }
            }, MATCH_PARENT, WRAP_CONTENT)
            addView(command(false).apply { setText(R.string.qr_cancel); setOnClickListener { finish() } }, MATCH_PARENT, WRAP_CONTENT)
        }
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val space = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(space.left + pad, space.top + pad, space.right + pad, space.bottom + pad)
            insets
        }
        setContentView(content)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else if (savedInstanceState == null) permission.launch(Manifest.permission.CAMERA)
        else unavailable()
    }

    private fun startCamera() {
        if (camera != null || isFinishing || isDestroyed) return
        try {
            val controller = LifecycleCameraController(this)
            camera = controller
            controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            controller.setImageAnalysisAnalyzer(worker) { frame ->
                try {
                    val code = decode(frame)
                    if (code != null) runOnUiThread { deliver(code) }
                } finally { frame.close() }
            }
            view.controller = controller
            controller.bindToLifecycle(this)
            val ready = controller.initializationFuture
            ready.addListener({
                if (!isDestroyed && runCatching { ready.get() }.isFailure) unavailable()
            }, androidx.core.content.ContextCompat.getMainExecutor(this))
        } catch (_: RuntimeException) { unavailable() }
    }

    private fun unavailable() {
        status.setText(R.string.qr_camera_error)
    }

    private fun deliver(value: String) {
        if (picking || isFinishing || isDestroyed || value.length > 2048) return
        setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_TEXT, value))
        finish()
    }

    override fun onDestroy() {
        camera?.clearImageAnalysisAnalyzer()
        camera?.unbind()
        worker.shutdown()
        super.onDestroy()
    }

    private fun decode(image: ImageProxy): String? {
        val y = image.planes.firstOrNull() ?: return null
        val buffer = y.buffer.duplicate()
        if (y.pixelStride != 1 || buffer.remaining() < y.rowStride * (image.height - 1) + image.width) return null
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        val source = PlanarYUVLuminanceSource(data, y.rowStride, image.height, 0, 0, image.width, image.height, false)
        return try { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text }
        catch (_: ReaderException) { null }
    }
}
