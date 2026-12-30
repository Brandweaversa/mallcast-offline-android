package za.co.mallcast.discovery

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
    private lateinit var count: TextView
    private lateinit var scanButton: TextView
    @Volatile private var scanning = false
    @Volatile private var scanGeneration = 0
    private var scanThread: Thread? = null

    private val panel = 0xFF101F31.toInt()
    private val panelRaised = 0xFF172A40.toInt()
    private val white = 0xFFF4F7FB.toInt()
    private val muted = 0xFF91A4B9.toInt()
    private val teal = 0xFF48D7C1.toInt()
    private val blue = 0xFF6CA8FF.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF07111F.toInt()
        window.navigationBarColor = 0xFF07111F.toInt()
        buildScreen()
        restartScan()
    }

    private fun buildScreen() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF07111F.toInt(), 0xFF0B1A2B.toInt(), 0xFF07111F.toInt())
            )
        }

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            setPadding(0, 0, 0, dp(8))
            addView(page)
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mark = TextView(this).apply {
            text = "M"
            textSize = 21f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(0xFF071923.toInt())
            background = rounded(teal, teal, 15)
        }
        brandRow.addView(mark, LinearLayout.LayoutParams(dp(44), dp(44)))
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, 0, 0)
        }
        brandText.addView(label("MALLCAST", 13f, white, true, 0.12f))
        brandText.addView(label("DEVICE DISCOVERY", 10f, muted, true, 0.11f))
        brandRow.addView(brandText, LinearLayout.LayoutParams(0, -2, 1f))
        val localChip = TextView(this).apply {
            text = "●  LOCAL"
            textSize = 10f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(teal)
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = rounded(0x223ED7C1, 0x5548D7C1, 30)
        }
        brandRow.addView(localChip)
        page.addView(brandRow)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(34), 0, dp(22))
        }
        header.addView(label("Discover your\ndevices", 34f, white, true))
        header.addView(label("Find and connect to MallCast screens on your network.", 14f, muted, false).apply {
            setPadding(0, dp(10), 0, 0)
        })
        page.addView(header)

        val scanCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            background = rounded(panelRaised, 0xFF29425C.toInt(), 22)
        }
        val scanTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pulse = TextView(this).apply {
            text = "⌁"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(teal)
            background = rounded(0x2248D7C1, 0x5548D7C1, 14)
        }
        scanTop.addView(pulse, LinearLayout.LayoutParams(dp(46), dp(46)))
        val scanCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        scanCopy.addView(label("Network scan", 16f, white, true))
        status = label("Searching your local network…", 12f, muted, false).apply {
            setPadding(0, dp(4), 0, 0)
        }
        scanCopy.addView(status)
        scanTop.addView(scanCopy, LinearLayout.LayoutParams(0, -2, 1f))
        val live = TextView(this).apply {
            text = "LIVE"
            textSize = 10f
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(teal)
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = rounded(0x2248D7C1, 0x5548D7C1, 30)
        }
        scanTop.addView(live)
        scanCard.addView(scanTop)
        val divider = View(this).apply { setBackgroundColor(0xFF2B4057.toInt()) }
        scanCard.addView(divider, LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(15)
            bottomMargin = dp(13)
        })
        val scanBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scanBottom.addView(label("Automatic discovery · No internet required", 11f, muted, false), LinearLayout.LayoutParams(0, -2, 1f))
        scanButton = TextView(this).apply {
            text = "↻  Scan again"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(white)
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = rounded(0xFF243B53.toInt(), 0xFF3B5875.toInt(), 12)
            setOnClickListener { restartScan() }
        }
        scanBottom.addView(scanButton)
        scanCard.addView(scanBottom)
        page.addView(scanCard)

        val devicesHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(27), 0, dp(13))
        }
        devicesHeader.addView(label("Available screens", 19f, white, true), LinearLayout.LayoutParams(0, -2, 1f))
        count = TextView(this).apply {
            text = "SCANNING"
            textSize = 10f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(blue)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(0x223F8DFF, 0x554F91D9, 30)
        }
        devicesHeader.addView(count)
        page.addView(devicesHeader)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list, LinearLayout.LayoutParams(-1, -2))

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(24), 0, dp(8))
        }
        footer.addView(label("SECURE LOCAL CONNECTION", 9f, muted, true, 0.12f))
        footer.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        footer.addView(label("MALLCAST  •  1.0", 9f, muted, true, 0.08f))
        page.addView(footer)

        setContentView(scroll)
    }

    private fun restartScan() {
        scanGeneration += 1
        val generation = scanGeneration
        scanning = false
        scanThread?.interrupt()
        devices.clear()
        render()
        scanning = true
        status.text = "Searching for MallCast screens…"
        scanButton.text = "◌  Scanning"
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
                while (scanning && generation == scanGeneration && !isFinishing) {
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
                        handler.post { if (generation == scanGeneration) render() }
                    } catch (_: java.net.SocketTimeoutException) {
                        val now = System.currentTimeMillis()
                        devices.entries.removeAll { now - it.value.seenAt > 10_000L }
                        handler.post { if (generation == scanGeneration) render() }
                    } catch (_: Exception) {
                        if (!scanning || generation != scanGeneration) break
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    if (generation == scanGeneration) {
                        status.text = "Could not scan this network. Check Wi-Fi access and try again."
                        scanButton.text = "↻  Try again"
                    }
                }
            } finally {
                socket?.close()
            }
        }, "MallCast-phone-discovery").apply { isDaemon = true; start() }
    }

    private fun render() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val found = devices.values.sortedBy { it.name.lowercase() }
        count.text = if (found.isEmpty()) "0 FOUND" else "${found.size} FOUND"
        status.text = if (found.isEmpty()) {
            "Looking for MallCast screens on this Wi-Fi…"
        } else {
            "Your screens are ready to connect."
        }
        scanButton.text = "↻  Scan again"

        if (found.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(29), dp(24), dp(29))
                background = rounded(panel, 0xFF253A50.toInt(), 20)
            }
            val icon = TextView(this).apply {
                text = "▣"
                textSize = 32f
                gravity = Gravity.CENTER
                setTextColor(blue)
                background = rounded(0x223F8DFF, 0x554F91D9, 19)
            }
            empty.addView(icon, LinearLayout.LayoutParams(dp(66), dp(66)).apply { bottomMargin = dp(16) })
            empty.addView(label("No screens found yet", 17f, white, true))
            empty.addView(label("Make sure your phone and MallCast TV are connected to the same Wi-Fi network or hotspot.", 12f, muted, false).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(17))
            })
            empty.addView(label("Keep this screen open while devices are discovered.", 11f, teal, true).apply {
                gravity = Gravity.CENTER
            })
            list.addView(empty)
            return
        }

        found.forEach { tv ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = rounded(panel, 0xFF263B52.toInt(), 19)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvIcon = TextView(this).apply {
                text = "▣"
                textSize = 25f
                gravity = Gravity.CENTER
                setTextColor(teal)
                background = rounded(0x2248D7C1, 0x5548D7C1, 15)
            }
            top.addView(tvIcon, LinearLayout.LayoutParams(dp(54), dp(54)))
            val identity = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            identity.addView(label(tv.name, 16f, white, true))
            identity.addView(label("MallCast TV  ·  ID ${tv.id.take(8).uppercase()}", 10f, muted, false).apply {
                setPadding(0, dp(5), 0, 0)
            })
            top.addView(identity, LinearLayout.LayoutParams(0, -2, 1f))
            val online = TextView(this).apply {
                text = "● ONLINE"
                textSize = 9f
                letterSpacing = 0.04f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(teal)
                setPadding(dp(9), dp(7), dp(9), dp(7))
                background = rounded(0x2248D7C1, 0x5548D7C1, 30)
            }
            top.addView(online)
            card.addView(top)

            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(66), dp(11), 0, dp(13))
            }
            details.addView(label("NETWORK ADDRESS", 9f, muted, true, 0.10f))
            details.addView(label("${tv.host}:${tv.port}", 13f, 0xFFD5E0EC.toInt(), false).apply {
                setPadding(0, dp(3), 0, dp(7))
            })
            details.addView(label("LAST SEEN  ·  ${timeAgo(tv.seenAt)}", 9f, muted, true, 0.07f))
            card.addView(details)

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val connect = TextView(this).apply {
                text = "Connect  →"
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFF061923.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(17), dp(13), dp(17), dp(13))
                background = rounded(teal, teal, 12)
                setOnClickListener { openManager(tv) }
            }
            actions.addView(connect, LinearLayout.LayoutParams(0, dp(46), 1f))
            val copy = TextView(this).apply {
                text = "▢"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(white)
                background = rounded(0xFF24384E.toInt(), 0xFF3B526A.toInt(), 12)
                setOnClickListener { copyAddress(tv) }
            }
            actions.addView(copy, LinearLayout.LayoutParams(dp(50), dp(46)).apply { leftMargin = dp(9) })
            card.addView(actions)
            list.addView(card)
        }
    }

    private fun openManager(tv: Tv) {
        val url = "http://${tv.host}:${tv.port}/"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "No browser is available to open this TV.", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyAddress(tv: Tv) {
        val address = "http://${tv.host}:${tv.port}/"
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("MallCast TV address", address))
        Toast.makeText(this, "TV address copied", Toast.LENGTH_SHORT).show()
    }

    private fun timeAgo(timestamp: Long): String {
        val seconds = ((System.currentTimeMillis() - timestamp).coerceAtLeast(0L)) / 1000L
        return when {
            seconds < 5 -> "JUST NOW"
            seconds < 60 -> "${seconds}s AGO"
            else -> "${seconds / 60}m AGO"
        }
    }

    private fun label(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
        spacing: Float = 0f
    ) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        letterSpacing = spacing
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun rounded(color: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        scanning = false
        scanGeneration += 1
        scanThread?.interrupt()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
