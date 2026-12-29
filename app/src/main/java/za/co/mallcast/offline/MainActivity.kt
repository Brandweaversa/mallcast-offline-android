package za.co.mallcast.offline

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.FileOutputStream

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var stage: FrameLayout
    private lateinit var image: ImageView
    private lateinit var video: PlayerView
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val media = mutableListOf<File>()
    private var index = 0
    private val imageDurationMs = 10_000L
    private var playing = false
    private val advance = Runnable { showNext() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadMedia()
        buildUi()
        updateStatus()
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 18)
            setBackgroundColor(0xFF101318.toInt())
        }
        val heading = TextView(this).apply {
            text = "MallCast Offline"
            textSize = 24f
            setTextColor(0xFFFFFFFF.toInt())
        }
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFB8C0CC.toInt())
            setPadding(0, 8, 0, 12)
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(makeButton("Import USB media") { chooseMedia() })
        controls.addView(makeButton("Play") { startPlayback() })
        controls.addView(makeButton("Stop") { stopPlayback() })
        controls.addView(makeButton("Clear all") { clearMedia() })
        stage = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        video = PlayerView(this).apply { useController = false; visibility = View.GONE }
        stage.addView(image, FrameLayout.LayoutParams(-1, -1))
        stage.addView(video, FrameLayout.LayoutParams(-1, -1))
        root.addView(heading)
        root.addView(status)
        root.addView(controls)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 14 })
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun chooseMedia() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 41)
    }

    @Deprecated("Legacy result API retained for Android 10 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 41 || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        data.data?.let { if (uris.isEmpty()) uris.add(it) }
        var added = 0
        uris.forEach { uri ->
            try {
                val target = File(mediaDir(), "media_" + System.currentTimeMillis() + "_" + added + extensionFor(uri))
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
                if (target.exists() && target.length() > 0) { media.add(target); added++ } else target.delete()
            } catch (_: Exception) { }
        }
        updateStatus()
        Toast.makeText(this, "$added file(s) imported to this device", Toast.LENGTH_LONG).show()
    }

    private fun extensionFor(uri: Uri): String {
        val mime = contentResolver.getType(uri) ?: ""
        return when {
            mime.startsWith("image/") -> when (mime) {
                "image/png" -> ".png"; "image/webp" -> ".webp"; "image/gif" -> ".gif"; else -> ".jpg"
            }
            mime.startsWith("video/") -> when (mime) {
                "video/webm" -> ".webm"; "video/3gpp" -> ".3gp"; else -> ".mp4"
            }
            else -> ".bin"
        }
    }

    private fun mediaDir(): File = File(filesDir, "playlist").apply { mkdirs() }
    private fun loadMedia() {
        media.clear()
        mediaDir().listFiles()?.filter { it.isFile && isSupported(it) }?.sortedBy { it.name }?.let { media.addAll(it) }
    }
    private fun isSupported(file: File) =
        file.extension.lowercase() in listOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "webm", "3gp", "m4v")

    private fun updateStatus() {
        if (::status.isInitialized) status.text = "${media.size} local file(s) • Images: 10 seconds each • Stored on this TV box"
    }

    private fun startPlayback() {
        if (media.isEmpty()) {
            Toast.makeText(this, "Import images or videos from USB first", Toast.LENGTH_SHORT).show()
            return
        }
        playing = true
        index = 0
        root.visibility = View.GONE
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
        if (::root.isInitialized) root.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        updateStatus()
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
        if (file.extension.lowercase() in listOf("mp4", "webm", "3gp", "m4v")) {
            image.visibility = View.GONE
            video.visibility = View.VISIBLE
            val exo = player ?: ExoPlayer.Builder(this).build().also {
                player = it
                video.player = it
                it.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED && playing) showNext()
                    }
                })
            }
            exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            exo.prepare()
            exo.play()
        } else {
            player?.stop()
            video.visibility = View.GONE
            image.visibility = View.VISIBLE
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) image.setImageBitmap(bitmap) else { showNext(); return }
            handler.postDelayed(advance, imageDurationMs)
        }
    }

    private fun clearMedia() {
        stopPlayback()
        mediaDir().listFiles()?.forEach { it.delete() }
        media.clear()
        updateStatus()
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
        super.onDestroy()
    }
}
