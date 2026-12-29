package com.example.micamnatural

import android.graphics.SurfaceTexture
import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.*
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var texture: TextureView
    private lateinit var status: TextView
    private lateinit var cameraManager: CameraManager
    private var cameraId: String? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSize = Size(1920, 1080)
    private var cameras: List<String> = emptyList()
    private var cameraIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            loadCameras()
        } else requestPermissions(arrayOf(Manifest.permission.CAMERA), 10)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101010.toInt())
        }
        texture = TextureView(this)
        root.addView(texture, LinearLayout.LayoutParams(-1, 0, 1f))
        status = TextView(this).apply {
            text = "MiCam Natural • прототип"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(8, 12, 8, 12)
        }
        root.addView(status)
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 24)
        }
        val switch = Button(this).apply {
            text = "Объектив"
            setOnClickListener { switchCamera() }
        }
        val shoot = Button(this).apply {
            text = "Снять фото"
            setOnClickListener { capturePhoto() }
        }
        controls.addView(switch, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(shoot, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(controls)
        setContentView(root)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                if (cameraId != null) openCamera()
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
    }

    private fun loadCameras() {
        try {
            cameras = cameraManager.cameraIdList.toList()
            if (cameras.isEmpty()) { status.text = "Камеры не найдены"; return }
            // Rear-facing camera IDs first; Xiaomi may expose logical and physical cameras differently.
            val rear = cameras.filter {
                cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            cameras = if (rear.isNotEmpty()) rear else cameras
            cameraIndex = 0
            cameraId = cameras[0]
            updateCameraLabel()
            if (texture.isAvailable) openCamera()
        } catch (e: Exception) { status.text = "Ошибка списка камер: ${e.message}" }
    }

    private fun updateCameraLabel() {
        val id = cameraId ?: return
        val chars = cameraManager.getCameraCharacteristics(id)
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val raw = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
        ) == true
        status.text = "Камера ${cameraIndex + 1}/${cameras.size} • RAW: ${if (raw) "есть" else "нет"}"
    }

    private fun switchCamera() {
        if (cameras.isEmpty()) return
        cameraIndex = (cameraIndex + 1) % cameras.size
        cameraId = cameras[cameraIndex]
        closeCamera()
        updateCameraLabel()
        if (texture.isAvailable) openCamera()
    }

    private fun openCamera() {
        val id = cameraId ?: return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val chars = cameraManager.getCameraCharacteristics(id)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)
            if (!sizes.isNullOrEmpty()) previewSize = sizes.maxByOrNull { it.width.toLong() * it.height }!!
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    startPreview()
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); cameraDevice = null }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); cameraDevice = null
                    runOnUiThread { status.text = "Ошибка камеры: $error" }
                }
            }, null)
        } catch (e: Exception) { status.text = "Не удалось открыть камеру: ${e.message}" }
    }

    private fun startPreview() {
        val device = cameraDevice ?: return
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(st)
        try {
            val chars = cameraManager.getCameraCharacteristics(device.id)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)
            val jpegSize = jpegSizes?.maxByOrNull { it.width.toLong() * it.height } ?: Size(4000, 3000)
            imageReader?.close()
            imageReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
            imageReader!!.setOnImageAvailableListener({ reader ->
                val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                val buffer: ByteBuffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                image.close()
                saveJpeg(bytes)
            }, null)
            device.createCaptureSession(
                listOf(previewSurface, imageReader!!.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        try {
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(previewSurface)
                                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                            }.build()
                            s.setRepeatingRequest(request, null, null)
                        } catch (e: Exception) { runOnUiThread { status.text = "Ошибка предпросмотра: ${e.message}" } }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        runOnUiThread { status.text = "Не удалось настроить камеру" }
                    }
                }, null
            )
        } catch (e: Exception) { status.text = "Ошибка запуска: ${e.message}" }
    }

    private fun capturePhoto() {
        val device = cameraDevice ?: return
        val s = session ?: return
        val reader = imageReader ?: return
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                set(CaptureRequest.JPEG_QUALITY, 96.toByte())
                set(CaptureRequest.JPEG_ORIENTATION, 90)
            }.build()
            s.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    runOnUiThread { status.text = "Снимок сделан • сохранение…" }
                }
            }, null)
        } catch (e: Exception) { status.text = "Ошибка съёмки: ${e.message}" }
    }

    private fun saveJpeg(bytes: ByteArray) {
        try {
            val name = "MiCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MiCamNatural")
            }
            val uri: Uri? = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            runOnUiThread { status.text = "Сохранено в Галерею • Pictures/MiCamNatural" }
        } catch (e: Exception) { runOnUiThread { status.text = "Ошибка сохранения: ${e.message}" } }
    }

    private fun closeCamera() {
        try { session?.close(); session = null; cameraDevice?.close(); cameraDevice = null; imageReader?.close(); imageReader = null } catch (_: Exception) {}
    }
    override fun onPause() { closeCamera(); super.onPause() }
    override fun onResume() { super.onResume(); if (texture.isAvailable && cameraId != null && cameraDevice == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera() }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) loadCameras()
        else status.text = "Нужно разрешение на камеру"
    }
}
