package za.co.mallcast.discovery

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

class DiscoveryActivity : Activity() {
    private data class Tv(val id: String, val name: String, val host: String, val port: Int, val seenAt: Long)
    private val devices = ConcurrentHashMap<String, Tv>()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    @Volatile private var scanning = false
    private var scanThread: Thread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 18)
            setBackgroundColor(0xFF081522.toInt())
        }
        val title = TextView(this).apply {
            text = "MallCast Discovery"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
        }
        status = TextView(this).apply {
            text = "Looking for MallCast TVs on this Wi-Fi…"
            textSize = 14f
            setTextColor(0xFFB8C8D8.toInt())
            setPadding(0, 10, 0, 14)
        }
        val scan = Button(this).apply {
            text = "Scan again"
            setOnClickListener { restartScan() }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        page.addView(title)
        page.addView(status)
        page.addView(scan)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        restartScan()
    }

    private fun restartScan() {
        devices.clear()
        render()
        scanThread?.interrupt()
        scanning = true
        status.text = "Searching the local network… Internet is not required."
        scanThread = Thread({
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1200
                    bind(InetSocketAddress(8766))
                }
                val buffer = ByteArray(4096)
                while (scanning && !isFinishing) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val data = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                        if (data.optString("type") != "mallcast-tv" || data.optInt("version") != 1) continue
                        val id = data.optString("id")
                        val name = data.optString("name", "MallCast TV")
                        val port = data.optInt("port", 8765)
                        if (id.isBlank() || port !in 1..65535) continue
                        devices[id] = Tv(id, name, packet.address.hostAddress ?: continue, port, System.currentTimeMillis())
                        handler.post { render() }
                    } catch (_: java.net.SocketTimeoutException) {
                        val now = System.currentTimeMillis()
                        devices.entries.removeAll { now - it.value.seenAt > 10_000L }
                        handler.post { render() }
                    } catch (_: Exception) {
                        if (!scanning) break
                    }
                }
            } catch (e: Exception) {
                handler.post { status.text = "Discovery could not start: ${e.localizedMessage ?: "network unavailable"}" }
            } finally {
                socket?.close()
            }
        }, "MallCast-phone-discovery").apply { isDaemon = true; start() }
    }

    private fun render() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val found = devices.values.sortedBy { it.name.lowercase() }
        status.text = if (found.isEmpty()) {
            "No TVs detected yet. Make sure the TV boxes and phone are on the same Wi-Fi or hotspot."
        } else {
            "${found.size} MallCast TV box(es) found · offline discovery"
        }
        found.forEach { tv ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 14, 16, 14)
                setBackgroundColor(0xFF183047.toInt())
                val params = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 }
                layoutParams = params
            }
            val name = TextView(this).apply {
                text = tv.name
                textSize = 19f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt())
            }
            val details = TextView(this).apply {
                text = "Online · ${tv.host}:${tv.port}\nTV ID: ${tv.id.take(8).uppercase()}"
                textSize = 13f
                setTextColor(0xFFB8C8D8.toInt())
                setPadding(0, 6, 0, 8)
            }
            val open = Button(this).apply {
                text = "Manage this TV in browser"
                setOnClickListener {
                    val url = "http://${tv.host}:${tv.port}/"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            }
            card.addView(name)
            card.addView(details)
            card.addView(open)
            list.addView(card)
        }
    }

    override fun onDestroy() {
        scanning = false
        scanThread?.interrupt()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
