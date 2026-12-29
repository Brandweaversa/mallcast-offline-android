package za.co.mallcast.offline

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Announces this TV to MallCast Discovery phones on the same local Wi-Fi.
 * Beacons contain no PIN or media information.
 */
class TvDiscoveryBeacon(
    private val deviceId: String,
    private val deviceName: String,
    private val httpPort: Int
) {
    @Volatile private var running = false
    private var worker: Thread? = null
    private var socket: DatagramSocket? = null

    @Synchronized fun start() {
        if (running) return
        running = true
        worker = Thread({
            try {
                val udp = DatagramSocket().apply { broadcast = true }
                socket = udp
                val payload = JSONObject()
                    .put("type", "mallcast-tv")
                    .put("version", 1)
                    .put("id", deviceId)
                    .put("name", deviceName)
                    .put("port", httpPort)
                    .toString().toByteArray(Charsets.UTF_8)
                val destination = InetAddress.getByName("255.255.255.255")
                while (running) {
                    try {
                        udp.send(DatagramPacket(payload, payload.size, destination, DISCOVERY_PORT))
                    } catch (_: Exception) {
                        if (!running) break
                    }
                    try { Thread.sleep(2500L) } catch (_: InterruptedException) { break }
                }
            } catch (_: Exception) {
                // Discovery is optional; the existing direct remote URL remains available.
            } finally {
                socket?.close()
                socket = null
            }
        }, "MallCast-TV-discovery").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        running = false
        worker?.interrupt()
        socket?.close()
        socket = null
        worker = null
    }

    companion object { const val DISCOVERY_PORT = 8766 }
}
