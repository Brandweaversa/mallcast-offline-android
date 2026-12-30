package za.co.mallcast.offline

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import org.json.JSONObject
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : Activity() {
    private lateinit var container: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var stage: FrameLayout
    private lateinit var playbackSurface: FrameLayout
    private lateinit var image: ImageView
    private lateinit var video: PlayerView
    private lateinit var status: TextView
    private lateinit var playlist: LinearLayout
    private lateinit var durationLabel: TextView
    private lateinit var durationSeek: SeekBar
    private lateinit var speedSeek: SeekBar
    private lateinit var orderSpinner: Spinner
    private lateinit var transitionSpinner: Spinner
    private lateinit var fitSpinner: Spinner
    private lateinit var orientationSpinner: Spinner
    private var playbackRotation = 0
    private lateinit var speedLabel: TextView
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val media = mutableListOf<File>()
    private var index = 0
    private var imageDurationMs = 10_000L
    private var playing = false
    private var orderMode = "Import order"
    private var transitionMode = "Random"
    private var animationDurationMs = 900L
    private var imageFitMode = "Fit"
    private val prefs by lazy { getSharedPreferences("mallcast_offline", MODE_PRIVATE) }
    private val advance = Runnable { showNext() }
    private lateinit var wifiServer: LocalWifiServer
    private var discoveryBeacon: TvDiscoveryBeacon? = null
    private var wifiPin = ""
    private var deviceId = ""
    private var deviceName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        imageDurationMs = prefs.getLong("image_duration_ms", 10_000L).coerceIn(1_000L, 300_000L)
        orderMode = prefs.getString("order_mode", "Import order") ?: "Import order"
        transitionMode = prefs.getString("transition_mode", "Random") ?: "Random"
        animationDurationMs = prefs.getLong("animation_duration_ms", 900L).coerceIn(200L, 3_000L)
        imageFitMode = prefs.getString("image_fit_mode", "Fit") ?: "Fit"
        playbackRotation = prefs.getInt("playback_rotation", 0).let { if (it in listOf(0, 90, 180, 270)) it else 0 }
        wifiPin = prefs.getString("local_wifi_pin", null) ?: (100000..999999).random().toString().also { prefs.edit().putString("local_wifi_pin", it).apply() }
        deviceId = prefs.getString("local_device_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("local_device_id", it).apply() }
        deviceName = prefs.getString("local_device_name", null) ?: "MallCast TV-${deviceId.takeLast(4).uppercase()}".also { prefs.edit().putString("local_device_name", it).apply() }
        loadMedia()
        buildUi()
        refreshUi()
        startLocalWifiServer()
        // When FreeKiosk launches the app after boot, resume the saved local playlist.
        if (media.isNotEmpty()) {
            handler.postDelayed({ if (!playing && !isFinishing) startPlayback() }, 700L)
        }
    }

    private fun buildUi() {
        container = FrameLayout(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF071525.toInt(), 0xFF172C42.toInt(), 0xFF080E19.toInt())) }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 18)
            background = glassDrawable(0xCC142337.toInt(), 28)
        }
        val heading = TextView(this).apply {
            text = "MallCast Offline"
            textSize = 26f
            setTextColor(0xFFFFFFFF.toInt())
        }
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFB8C0CC.toInt())
            setPadding(0, 7, 0, 12)
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = glassDrawable(0x663B6C91.toInt(), 22); setPadding(10, 8, 10, 8) }
        controls.addView(makeButton("Choose files — USB or device") { chooseMedia() }, LinearLayout.LayoutParams(-1, -2))
        controls.addView(makeButton("Import a folder — USB or device") { chooseFolder() }, LinearLayout.LayoutParams(-1, -2))
        controls.addView(makeButton("Play playlist") { startPlayback() }, LinearLayout.LayoutParams(-1, -2))
        controls.addView(makeButton("Clear playlist") { clearMedia() }, LinearLayout.LayoutParams(-1, -2))
        controls.addView(makeButton("Select this TV — connection QR") { showConnectionDialog() }, LinearLayout.LayoutParams(-1, -2))

        val settingsTitle = TextView(this).apply {
            text = "PLAYBACK SETTINGS"
            textSize = 12f
            setTextColor(0xFF9AA7B8.toInt())
            setPadding(0, 14, 0, 4)
        }
        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        durationLabel = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
        }
        durationSeek = SeekBar(this).apply {
            max = 299
            progress = (imageDurationMs / 1_000L - 1L).toInt().coerceIn(0, 299)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    imageDurationMs = (progress + 1L) * 1_000L
                    updateDurationLabel()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    prefs.edit().putLong("image_duration_ms", imageDurationMs).apply()
                }
            })
        }
        settings.addView(durationLabel, LinearLayout.LayoutParams(-1, -2))
        settings.addView(durationSeek, LinearLayout.LayoutParams(-1, -2))
        orderSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Import order", "Name A–Z", "Name Z–A"))
            setSelection(listOf("Import order", "Name A–Z", "Name Z–A").indexOf(orderMode).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selected = listOf("Import order", "Name A–Z", "Name Z–A")[position]
                    if (selected != orderMode) {
                        orderMode = selected
                        prefs.edit().putString("order_mode", orderMode).apply()
                        applyOrdering()
                        refreshUi()
                    }
                }
            }
        }
        settings.addView(orderSpinner, LinearLayout.LayoutParams(-1, -2))
        val transitionTitle = TextView(this).apply {
            text = "MEDIA TRANSITION"
            textSize = 12f
            setTextColor(0xFF9AA7B8.toInt())
            setPadding(0, 12, 0, 4)
        }
        transitionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Random", "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down", "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain", "Flip X", "Flip Y", "Ripple", "Ken Burns", "None"))
            setSelection(listOf("Random", "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down", "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain", "Flip X", "Flip Y", "Ripple", "Ken Burns", "None").indexOf(transitionMode).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    transitionMode = listOf("Random", "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down", "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain", "Flip X", "Flip Y", "Ripple", "Ken Burns", "None")[position]
                    prefs.edit().putString("transition_mode", transitionMode).apply()
                }
            }
        }
        val speedTitle = TextView(this).apply { text = "ANIMATION SPEED"; textSize = 12f; setTextColor(0xFF9AAFC4.toInt()); setPadding(0, 12, 0, 2) }
        speedLabel = TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 14f; text = "${animationDurationMs} ms" }
        speedSeek = SeekBar(this).apply {
            max = 28
            progress = ((animationDurationMs - 200L) / 100L).toInt().coerceIn(0, 28)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { animationDurationMs = 200L + progress * 100L; speedLabel.text = "${animationDurationMs} ms" }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) { prefs.edit().putLong("animation_duration_ms", animationDurationMs).apply() }
            })
        }
        val fitTitle = TextView(this).apply { text = "IMAGE DISPLAY"; textSize = 12f; setTextColor(0xFF9AAFC4.toInt()); setPadding(0, 12, 0, 2) }
        val orientationTitle = TextView(this).apply { text = "PLAYBACK ROTATION"; textSize = 12f; setTextColor(0xFF9AAFC4.toInt()); setPadding(0, 12, 0, 2) }
        orientationSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("0° — Normal landscape", "90° — Portrait clockwise", "180° — Upside down", "270° — Portrait counter-clockwise"))
            setSelection(listOf(0, 90, 180, 270).indexOf(playbackRotation).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    playbackRotation = listOf(0, 90, 180, 270)[position]
                    prefs.edit().putInt("playback_rotation", playbackRotation).apply()
                }
            }
        }
        fitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Fit", "Fill / Crop"))
            setSelection(if (imageFitMode == "Fill / Crop") 1 else 0)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { imageFitMode = if (position == 1) "Fill / Crop" else "Fit"; prefs.edit().putString("image_fit_mode", imageFitMode).apply() }
            }
        }
        val playlistHeading = TextView(this).apply {
            text = "LOCAL PLAYLIST  •  Use ↑ and ↓ to change playback order"
            textSize = 12f
            setTextColor(0xFF9AA7B8.toInt())
            setPadding(0, 14, 0, 6)
        }
        playlist = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(controls)
        content.addView(settingsTitle)
        content.addView(settings)
        content.addView(transitionTitle)
        content.addView(transitionSpinner)
        content.addView(speedTitle)
        content.addView(speedLabel)
        content.addView(speedSeek)
        content.addView(fitTitle)
        content.addView(fitSpinner)
        content.addView(orientationTitle)
        content.addView(orientationSpinner)
        content.addView(playlistHeading)
        content.addView(playlist)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isVerticalScrollBarEnabled = true
            addView(content)
        }
        root.addView(heading)
        root.addView(status)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        stage = FrameLayout(this).apply { setBackgroundColor(0xFFFFFFFF.toInt()); visibility = View.GONE }
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        video = PlayerView(this).apply { useController = false; visibility = View.GONE; setBackgroundColor(0xFFFFFFFF.toInt()); setShutterBackgroundColor(0xFFFFFFFF.toInt()) }
        playbackSurface = FrameLayout(this).apply {
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        playbackSurface.addView(image, FrameLayout.LayoutParams(-1, -1))
        playbackSurface.addView(video, FrameLayout.LayoutParams(-1, -1))
        stage.addView(playbackSurface, FrameLayout.LayoutParams(-1, -1))
        val exitPlayback = Button(this).apply {
            text = "×"
            textSize = 19f
            setTextColor(0xCCFFFFFF.toInt())
            background = glassDrawable(0x55304050, 18)
            minWidth = (34 * resources.displayMetrics.density).toInt()
            minHeight = (34 * resources.displayMetrics.density).toInt()
            setPadding(0, 0, 0, 0)
            contentDescription = "Exit playback"
            alpha = 0.48f
            setOnClickListener { stopPlayback() }
        }
        stage.addView(exitPlayback, FrameLayout.LayoutParams(
            (38 * resources.displayMetrics.density).toInt(),
            (38 * resources.displayMetrics.density).toInt(),
            Gravity.TOP or Gravity.END
        ).apply {
            val margin = (8 * resources.displayMetrics.density).toInt()
            setMargins(margin, margin, margin, margin)
        })
        exitPlayback.bringToFront()
        container.addView(root, FrameLayout.LayoutParams(-1, -1))
        container.addView(stage, FrameLayout.LayoutParams(-1, -1))
        setContentView(container)
        updateDurationLabel()
    }

    private fun startLocalWifiServer() {
        try {
            wifiServer = LocalWifiServer(mediaDir(), wifiPin, deviceId, { deviceName }, { media.toList() }, {
                JSONObject().put("duration", imageDurationMs).put("order", orderMode)
                    .put("transition", transitionMode).put("speed", animationDurationMs)
                    .put("fit", imageFitMode).put("rotation", playbackRotation).toString()
            }, {
                runOnUiThread { loadMedia(); refreshUi() }
            }, { payload ->
                runOnUiThread { applyRemoteSettings(payload) }
            })
            wifiServer.start(10_000, false)
            discoveryBeacon = TvDiscoveryBeacon(deviceId, { deviceName }, 8765).also { it.start() }
        } catch (e: Exception) {
            Toast.makeText(this, "Local Wi-Fi setup could not start: " + (e.localizedMessage ?: "unknown error"), Toast.LENGTH_LONG).show()
        }
        refreshUi()
    }

    private fun applyRemoteSettings(payload: String) {
        try {
            val data = JSONObject(payload)
            val requestedNames = data.optJSONArray("names")
            val available = mediaDir().listFiles()?.filter { it.isFile && isSupported(it) } ?: emptyList()
            val byName = available.associateBy { it.name }
            val reordered = mutableListOf<File>()
            if (requestedNames != null) {
                for (i in 0 until requestedNames.length()) {
                    val name = requestedNames.optString(i)
                    if (name == File(name).name) byName[name]?.let { if (it !in reordered) reordered.add(it) }
                }
            }
            available.filter { it !in reordered }.sortedBy { it.name.lowercase() }.forEach { reordered.add(it) }
            val requestedOrder = data.optString("order", "Import order")
            if (requestedOrder == "Name A–Z") reordered.sortBy { it.name.lowercase() }
            if (requestedOrder == "Name Z–A") reordered.sortByDescending { it.name.lowercase() }
            media.clear(); media.addAll(reordered); orderMode = requestedOrder.takeIf { it in listOf("Import order", "Name A–Z", "Name Z–A") } ?: "Import order"
            imageDurationMs = data.optLong("duration", imageDurationMs).coerceIn(1_000L, 300_000L)
            transitionMode = data.optString("transition", transitionMode).takeIf { it in listOf("Random", "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down", "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain", "Flip X", "Flip Y", "Ripple", "Ken Burns", "None") } ?: transitionMode
            animationDurationMs = data.optLong("speed", animationDurationMs).coerceIn(200L, 3_000L)
            imageFitMode = data.optString("fit", imageFitMode).takeIf { it == "Fit" || it == "Fill / Crop" } ?: imageFitMode
            playbackRotation = data.optInt("rotation", playbackRotation).let { if (it in listOf(0, 90, 180, 270)) it else playbackRotation }
            prefs.edit().putString("playlist_order", media.joinToString("|") { it.name }).putString("order_mode", orderMode).putLong("image_duration_ms", imageDurationMs).putString("transition_mode", transitionMode).putLong("animation_duration_ms", animationDurationMs).putString("image_fit_mode", imageFitMode).putInt("playback_rotation", playbackRotation).apply()
            if (::durationSeek.isInitialized) durationSeek.progress = (imageDurationMs / 1_000L - 1L).toInt()
            if (::speedSeek.isInitialized) speedSeek.progress = ((animationDurationMs - 200L) / 100L).toInt()
            if (::orderSpinner.isInitialized) orderSpinner.setSelection(listOf("Import order", "Name A–Z", "Name Z–A").indexOf(orderMode).coerceAtLeast(0))
            if (::transitionSpinner.isInitialized) transitionSpinner.setSelection(listOf("Random", "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down", "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain", "Flip X", "Flip Y", "Ripple", "Ken Burns", "None").indexOf(transitionMode).coerceAtLeast(0))
            if (::fitSpinner.isInitialized) fitSpinner.setSelection(if (imageFitMode == "Fill / Crop") 1 else 0)
            if (::orientationSpinner.isInitialized) orientationSpinner.setSelection(listOf(0, 90, 180, 270).indexOf(playbackRotation).coerceAtLeast(0))
            if (::speedLabel.isInitialized) speedLabel.text = "${animationDurationMs} ms"
            updateDurationLabel(); refreshUi()
            if (playing && media.isNotEmpty()) {
                index = index.coerceIn(0, media.lastIndex)
                requestedOrientation = if (playbackRotation == 90 || playbackRotation == 270) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                stage.post {
                    val rotated = playbackRotation == 90 || playbackRotation == 270
                    val params = playbackSurface.layoutParams as FrameLayout.LayoutParams
                    params.width = if (rotated) stage.height else stage.width; params.height = if (rotated) stage.width else stage.height; params.gravity = Gravity.CENTER
                    playbackSurface.layoutParams = params; playbackSurface.pivotX = playbackSurface.width / 2f; playbackSurface.pivotY = playbackSurface.height / 2f; playbackSurface.rotation = playbackRotation.toFloat()
                }
                showCurrent()
            }
        } catch (e: Exception) { Toast.makeText(this, "Remote update could not be applied: ${e.localizedMessage ?: "invalid settings"}", Toast.LENGTH_LONG).show() }
    }
    private fun showConnectionDialog() {
        val address = localIpv4Address()
        if (address == null) {
            AlertDialog.Builder(this).setTitle(deviceName)
                .setMessage("Connect this TV box to the same Wi-Fi hotspot or network as your phone, then try again.")
                .setPositiveButton("OK", null).show()
            return
        }
        val url = "http://$address:8765"
        val qrBitmap = try {
            val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 640, 640)
            Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).also { bitmap ->
                for (y in 0 until 640) for (x in 0 until 640) bitmap.setPixel(x, y, if (matrix[x, y]) 0xFF071525.toInt() else 0xFFFFFFFF.toInt())
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not create connection QR code", Toast.LENGTH_LONG).show()
            return
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(22, 12, 22, 8)
        }
        content.addView(ImageView(this).apply {
            setImageBitmap(qrBitmap)
            contentDescription = "QR code for $deviceName"
            adjustViewBounds = true
        }, LinearLayout.LayoutParams((240 * resources.displayMetrics.density).toInt(), (240 * resources.displayMetrics.density).toInt()))
        content.addView(TextView(this).apply {
            text = "$deviceName\nDevice ID: \${deviceId.take(8).uppercase()}\n$url\nPIN: $wifiPin"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(0xFF172536.toInt())
            setPadding(8, 12, 8, 12)
        })
        AlertDialog.Builder(this).setTitle("Connect to this TV")
            .setView(content)
            .setNeutralButton("Rename TV") { _, _ -> renameDevice() }
            .setPositiveButton("Done", null).show()
    }

    private fun renameDevice() {
        val field = EditText(this).apply { setText(deviceName); selectAll(); hint = "TV name" }
        AlertDialog.Builder(this).setTitle("Name this TV box").setView(field)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim().take(40)
                if (name.isNotBlank()) {
                    deviceName = name
                    prefs.edit().putString("local_device_name", deviceName).apply()
                    refreshUi()
                    Toast.makeText(this, "TV name saved", Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private fun localIpv4Address(): String? {
        return try {
            val interfaces = java.util.Collections.list(NetworkInterface.getNetworkInterfaces()).filter { it.isUp && !it.isLoopback }
            val candidates = interfaces.flatMap { network ->
                java.util.Collections.list(network.inetAddresses).filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .map { network.name to (it.hostAddress ?: "") }
            }.filter { it.second.isNotBlank() }
            (candidates.firstOrNull { it.first.startsWith("wlan", true) || it.first.startsWith("wifi", true) } ?: candidates.firstOrNull())?.second
        } catch (_: Exception) { null }
    }

    private fun glassDrawable(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius * resources.displayMetrics.density
        setColor(color)
        setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), 0x66B9DFFF)
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(0xFFF5FAFF.toInt())
            background = glassDrawable(0x884A789A.toInt(), 18)
            isFocusable = true
            isFocusableInTouchMode = true
            minHeight = (52 * resources.displayMetrics.density).toInt()
            setOnClickListener { action() }
        }

    private fun updateDurationLabel() {
        if (::durationLabel.isInitialized) durationLabel.text = "Images: ${imageDurationMs / 1_000L}s"
    }

    private fun chooseMedia() {
        // Prefer Android's document picker, then fall back to a third-party file manager.
        val documentIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_TITLE, "Choose photos or videos from USB or device storage")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(documentIntent, 41)
        } catch (_: android.content.ActivityNotFoundException) {
            try {
                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                @Suppress("DEPRECATION")
                startActivityForResult(Intent.createChooser(contentIntent, "Choose media from USB"), 41)
            } catch (e: Exception) {
                Toast.makeText(this, "No compatible file picker found: ${e.localizedMessage ?: "unsupported on this device"}", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "File browser could not open: ${e.localizedMessage ?: "unsupported on this device"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseFolder() {
        // If the TV firmware has no folder picker, let a file manager return selected media files.
        val treeIntent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(Intent.EXTRA_TITLE, "Choose a media folder on USB or device storage")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(treeIntent, 42)
        } catch (_: android.content.ActivityNotFoundException) {
            try {
                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                @Suppress("DEPRECATION")
                startActivityForResult(Intent.createChooser(contentIntent, "Select media files from USB"), 41)
                Toast.makeText(this, "Folder selection is unavailable. Select the media files instead.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "No compatible file picker found: ${e.localizedMessage ?: "unsupported on this device"}", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Folder browser could not open: ${e.localizedMessage ?: "unsupported on this device"}", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Legacy result API retained for Android 10 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null || (data.data == null && data.clipData == null)) {
            if (requestCode == 41 || requestCode == 42) {
                Toast.makeText(this, "No media selected.", Toast.LENGTH_SHORT).show()
            }
            return
        }
        var added = 0
        var failed = 0
        if (requestCode == 41) {
            val uris = mutableListOf<Uri>()
            data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
            if (uris.isEmpty()) data.data?.let { uris.add(it) }
            uris.forEach { uri ->
                try {
                    if (copyMediaUri(uri)) added++ else failed++
                } catch (_: Exception) { failed++ }
            }
        } else if (requestCode == 42) {
            try {
                val tree = data.data!!
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                contentResolver.takePersistableUriPermission(tree, flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val result = importFolder(tree, 0)
                added = result.first
                failed = result.second
            } catch (e: Exception) {
                Toast.makeText(this, "Could not read that folder: ${e.localizedMessage ?: "access denied"}", Toast.LENGTH_LONG).show()
                return
            }
        } else return
        applyOrdering()
        saveOrder()
        refreshUi()
        val message = if (added > 0) "Imported $added file(s). ${if (failed > 0) "$failed skipped." else "USB can now be removed."}" else "No supported media imported. $failed file(s) could not be read."
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun copyMediaUri(uri: Uri): Boolean {
        val mime = contentResolver.getType(uri) ?: ""
        val name = displayName(uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val image = mime.startsWith("image/") || ext in listOf("jpg", "jpeg", "png", "webp", "gif")
        val videoFile = mime.startsWith("video/") || ext in listOf("mp4", "webm", "3gp", "m4v", "mkv")
        if (!image && !videoFile) return false
        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(90).ifBlank { "media_${System.currentTimeMillis()}" }
        val finalName = if (ext in supportedExtensions) safeName else safeName + extensionFor(uri)
        val target = uniqueTarget(finalName)
        return try {
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
                true
            } ?: false
            if (copied && target.exists() && target.length() > 0) {
                media.add(target)
                true
            } else {
                target.delete()
                false
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    private fun importFolder(treeUri: Uri, depth: Int): Pair<Int, Int> {
        if (depth > 12) return Pair(0, 1)
        var added = 0
        var failed = 0
        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
        contentResolver.query(childrenUri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
            val mimeCol = cursor.getColumnIndex(Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idCol)
                val mime = cursor.getString(mimeCol) ?: ""
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                if (mime == Document.MIME_TYPE_DIR) {
                    val nested = importFolder(childUri, depth + 1)
                    added += nested.first
                    failed += nested.second
                } else {
                    try {
                        if (copyMediaUri(childUri)) added++ else failed++
                    } catch (_: Exception) { failed++ }
                }
            }
        } ?: run { failed++ }
        return Pair(added, failed)
    }

    private fun displayName(uri: Uri): String {
        var name: String? = null
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0)
        }
        return name?.takeIf { it.isNotBlank() } ?: "media_${System.currentTimeMillis()}${extensionFor(uri)}"
    }

    private fun uniqueTarget(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
        var candidate = File(mediaDir(), name)
        var n = 2
        while (candidate.exists()) candidate = File(mediaDir(), "${base}_$n$ext").also { n++ }
        return candidate
    }

    private fun extensionFor(uri: Uri): String {
        val mime = contentResolver.getType(uri) ?: ""
        return when {
            mime == "image/png" -> ".png"
            mime == "image/webp" -> ".webp"
            mime == "image/gif" -> ".gif"
            mime.startsWith("image/") -> ".jpg"
            mime == "video/webm" -> ".webm"
            mime == "video/3gpp" -> ".3gp"
            mime == "video/x-matroska" -> ".mkv"
            mime.startsWith("video/") -> ".mp4"
            else -> ".bin"
        }
    }

    private val supportedExtensions = listOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "webm", "3gp", "m4v", "mkv")
    private fun mediaDir(): File = File(filesDir, "playlist").apply { mkdirs() }

    private fun loadMedia() {
        media.clear()
        val files = mediaDir().listFiles()?.filter { it.isFile && isSupported(it) } ?: emptyList()
        val saved = prefs.getString("playlist_order", null)?.split("|")?.filter { it.isNotBlank() } ?: emptyList()
        val byName = files.associateBy { it.name }
        saved.forEach { name -> byName[name]?.let { media.add(it) } }
        files.filter { it.name !in saved }.sortedBy { it.name.lowercase() }.forEach { media.add(it) }
        applyOrdering()
    }

    private fun isSupported(file: File) = file.extension.lowercase() in supportedExtensions

    private fun applyOrdering() {
        when (orderMode) {
            "Name A–Z" -> media.sortBy { it.name.lowercase() }
            "Name Z–A" -> media.sortByDescending { it.name.lowercase() }
        }
        saveOrder()
    }

    private fun saveOrder() {
        prefs.edit().putString("playlist_order", media.joinToString("|") { it.name }).apply()
    }

    private fun refreshUi() {
        if (::status.isInitialized) {
            val address = localIpv4Address()
            val wifiAddress = if (address != null) "http://$address:8765" else "Connect TV box to your phone hotspot"
            status.text = "$deviceName  •  ID: ${deviceId.take(8).uppercase()}\n${media.size} local item(s)  •  Saved on this TV box  •  No internet required\nLOCAL WI-FI SETUP: $wifiAddress  •  PIN: $wifiPin"
            playlist.removeAllViews()
            if (media.isEmpty()) {
                playlist.addView(TextView(this).apply {
                    text = "Your playlist is empty. Upload over Local Wi-Fi or import from USB."
                    setTextColor(0xFFB8C0CC.toInt())
                    setPadding(8, 16, 8, 16)
                })
            }
            media.forEachIndexed { position, file ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(8, 3, 8, 3)
                    background = glassDrawable(if (position % 2 == 0) 0x553D6686.toInt() else 0x44314E6B.toInt(), 14)
                }
                val thumb = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = glassDrawable(0xFF263D54.toInt(), 10)
                    setImageBitmap(createThumbnail(file))
                    contentDescription = "Preview of ${file.name}"
                }
                val thumbSize = (68 * resources.displayMetrics.density).toInt()
                val thumbParams = LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                    setMargins(0, 0, (8 * resources.displayMetrics.density).toInt(), 0)
                }
                row.addView(thumb, thumbParams)
                val info = TextView(this).apply {
                    text = "${position + 1}. ${file.name}\n${if (isVideo(file)) "VIDEO" else "IMAGE"}  •  ${formatBytes(file.length())}"
                    textSize = 13f
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(6, 5, 6, 5)
                }
                row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(makeButton("↑") { moveItem(position, -1) })
                row.addView(makeButton("↓") { moveItem(position, 1) })
                row.addView(makeButton("Remove") { removeItem(position) })
                playlist.addView(row)
            }
        }
    }

    private fun createThumbnail(file: File): Bitmap? {
        val targetPixels = (180 * resources.displayMetrics.density).toInt().coerceAtLeast(120)
        return try {
            if (isVideo(file)) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L)
                } finally {
                    retriever.release()
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > targetPixels * 2 || bounds.outHeight / sample > targetPixels * 2) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                })
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format("%.0f KB", bytes / 1024.0)
    }

    private fun isVideo(file: File) = file.extension.lowercase() in listOf("mp4", "webm", "3gp", "m4v", "mkv")

    private fun moveItem(position: Int, direction: Int) {
        if (orderMode != "Import order") {
            orderSpinner.setSelection(0)
            orderMode = "Import order"
            prefs.edit().putString("order_mode", orderMode).apply()
        }
        val target = position + direction
        if (target !in media.indices) return
        val item = media.removeAt(position)
        media.add(target, item)
        saveOrder()
        refreshUi()
    }

    private fun removeItem(position: Int) {
        if (position !in media.indices) return
        val file = media.removeAt(position)
        file.delete()
        if (index >= media.size) index = 0
        saveOrder()
        refreshUi()
        Toast.makeText(this, "Removed ${file.name}", Toast.LENGTH_SHORT).show()
    }

    private fun startPlayback() {
        if (media.isEmpty()) {
            Toast.makeText(this, "Upload media over Local Wi-Fi or import from USB first", Toast.LENGTH_SHORT).show()
            return
        }
        requestedOrientation = if (playbackRotation == 90 || playbackRotation == 270)
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        playing = true
        index = 0
        root.visibility = View.GONE
        stage.visibility = View.VISIBLE
        stage.rotation = 0f
        playbackSurface.rotation = 0f
        stage.post {
            if (!playing) return@post
            val screenWidth = stage.width
            val screenHeight = stage.height
            val rotated = playbackRotation == 90 || playbackRotation == 270
            val surfaceParams = playbackSurface.layoutParams as FrameLayout.LayoutParams
            surfaceParams.width = if (rotated) screenHeight else screenWidth
            surfaceParams.height = if (rotated) screenWidth else screenHeight
            surfaceParams.gravity = Gravity.CENTER
            playbackSurface.layoutParams = surfaceParams
            playbackSurface.post {
                playbackSurface.pivotX = playbackSurface.width / 2f
                playbackSurface.pivotY = playbackSurface.height / 2f
                playbackSurface.rotation = playbackRotation.toFloat()
            }
        }
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        showCurrent()
    }

    private fun stopPlayback() {
        playing = false
        handler.removeCallbacks(advance)
        player?.stop()
        video.visibility = View.GONE
        image.visibility = View.GONE
        stage.visibility = View.GONE
        stage.rotation = 0f
        playbackSurface.animate().cancel()
        playbackSurface.rotation = 0f
        val surfaceParams = playbackSurface.layoutParams as FrameLayout.LayoutParams
        surfaceParams.width = ViewGroup.LayoutParams.MATCH_PARENT
        surfaceParams.height = ViewGroup.LayoutParams.MATCH_PARENT
        surfaceParams.gravity = Gravity.CENTER
        playbackSurface.layoutParams = surfaceParams
        root.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        refreshUi()
    }

    private fun showNext() {
        if (!playing || media.isEmpty()) return
        index = (index + 1) % media.size
        showCurrent()
    }

    private fun showCurrent() {
        if (!playing || media.isEmpty()) return
        handler.removeCallbacks(advance)
        val file = media[index]
        if (isVideo(file)) {
            image.visibility = View.GONE
            video.visibility = View.VISIBLE
            val exo = player ?: ExoPlayer.Builder(this).build().also {
                player = it
                video.player = it
                it.repeatMode = Player.REPEAT_MODE_OFF
                it.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED && playing) showNext()
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        Toast.makeText(this@MainActivity, "Could not play ${file.name}", Toast.LENGTH_SHORT).show()
                        if (playing) showNext()
                    }
                })
            }
            animateMediaTransition(video)
            exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            exo.prepare()
            exo.play()
        } else {
            player?.stop()
            video.visibility = View.GONE
            image.visibility = View.VISIBLE
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) {
                image.setImageBitmap(bitmap)
                image.scaleType = if (imageFitMode == "Fill / Crop") ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                animateMediaTransition(image)
            } else { showNext(); return }
            handler.postDelayed(advance, imageDurationMs)
        }
    }

    private fun animateMediaTransition(target: View) {
        target.animate().cancel()
        val choices = listOf(
            "Fade", "Slide Left", "Slide Right", "Slide Up", "Slide Down",
            "Zoom In", "Zoom Out", "Rotate", "Bounce", "Drift", "Curtain",
            "Flip X", "Flip Y", "Ripple", "Ken Burns"
        )
        val effect = if (transitionMode == "Random") choices.random() else transitionMode
        val duration = animationDurationMs
        val width = resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
        val height = resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)

        target.alpha = 1f
        target.translationX = 0f
        target.translationY = 0f
        target.rotation = 0f
        target.rotationX = 0f
        target.rotationY = 0f
        target.scaleX = 1f
        target.scaleY = 1f
        target.pivotX = width / 2f
        target.pivotY = height / 2f
        target.cameraDistance = 8000f * resources.displayMetrics.density

        val animation = target.animate().setDuration(duration)
            .setInterpolator(android.view.animation.DecelerateInterpolator())

        when (effect) {
            "Fade" -> { target.alpha = 0f; animation.alpha(1f).start() }
            "Slide Left" -> { target.translationX = width; animation.translationX(0f).start() }
            "Slide Right" -> { target.translationX = -width; animation.translationX(0f).start() }
            "Slide Up" -> { target.translationY = height; animation.translationY(0f).start() }
            "Slide Down" -> { target.translationY = -height; animation.translationY(0f).start() }
            "Zoom In" -> { target.scaleX = 0.55f; target.scaleY = 0.55f; target.alpha = 0f; animation.scaleX(1f).scaleY(1f).alpha(1f).start() }
            "Zoom Out" -> { target.scaleX = 1.45f; target.scaleY = 1.45f; target.alpha = 0f; animation.scaleX(1f).scaleY(1f).alpha(1f).start() }
            "Rotate" -> { target.rotation = 7f; target.scaleX = 0.82f; target.scaleY = 0.82f; target.alpha = 0f; animation.rotation(0f).scaleX(1f).scaleY(1f).alpha(1f).start() }
            "Bounce" -> { target.scaleX = 0.55f; target.scaleY = 0.55f; target.alpha = 0f; animation.setInterpolator(android.view.animation.OvershootInterpolator(1.25f)).scaleX(1f).scaleY(1f).alpha(1f).start() }
            "Drift" -> { target.translationY = height * 0.08f; target.alpha = 0f; animation.translationY(0f).alpha(1f).start() }
            "Curtain" -> { target.pivotX = 0f; target.scaleX = 0.02f; animation.scaleX(1f).start() }
            "Flip X" -> { target.rotationX = -78f; target.alpha = 0f; animation.rotationX(0f).alpha(1f).start() }
            "Flip Y" -> { target.rotationY = 78f; target.alpha = 0f; animation.rotationY(0f).alpha(1f).start() }
            "Ripple" -> { target.scaleX = 0.86f; target.scaleY = 0.86f; target.alpha = 0f; animation.scaleX(1f).scaleY(1f).alpha(1f).start() }
            "Ken Burns" -> { target.scaleX = 1.02f; target.scaleY = 1.02f; target.alpha = 0f; animation.scaleX(1.08f).scaleY(1.08f).alpha(1f).start() }
            else -> { target.alpha = 1f; target.animate().cancel() }
        }
    }

    private fun clearMedia() {
        stopPlayback()
        mediaDir().listFiles()?.forEach { it.delete() }
        media.clear()
        saveOrder()
        refreshUi()
        Toast.makeText(this, "Local playlist cleared", Toast.LENGTH_SHORT).show()
    }

    @Deprecated("Deprecated by Android; retained for compatibility")
    override fun onBackPressed() {
        if (playing) stopPlayback() else super.onBackPressed()
    }

    override fun onDestroy() {
        handler.removeCallbacks(advance)
        player?.release()
        player = null
        discoveryBeacon?.stop()
        discoveryBeacon = null
        if (::wifiServer.isInitialized) wifiServer.stop()
        super.onDestroy()
    }
}
