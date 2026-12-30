package za.co.mallcast.offline

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/**
 * Announces this TV to MallCast Discovery phones on the same local Wi-Fi.
 * Sends to each interface's actual subnet broadcast address, with a global
 * broadcast fallback. Beacons contain no PIN or media information.
 */
class TvDiscoveryBeacon(
    private val deviceId: String,
    private val deviceName: () -> String,
    private val httpPort: Int
) {
    @Volatile private var running = false
    private var worker: Thread? = null

    @Synchronized fun start() {
        if (running) return
        running = true
        worker = Thread({
            while (running) {
                try {
                    val payload = JSONObject()
                        .put("type", "mallcast-tv")
                        .put("version", 1)
                        .put("id", deviceId)
                        .put("name", deviceName())
                        .put("port", httpPort)
                        .toString().toByteArray(Charsets.UTF_8)
                    sendOnLocalInterfaces(payload)
                } catch (_: Exception) {
                    // Discovery is optional; direct local URL remains available.
                }
                try { Thread.sleep(2000L) } catch (_: InterruptedException) { break }
            }
        }, "MallCast-TV-discovery").apply { isDaemon = true; start() }
    }

    private fun sendOnLocalInterfaces(payload: ByteArray) {
        var sent = false
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements() && running) {
            val network = interfaces.nextElement()
            try {
                if (!network.isUp || network.isLoopback) continue
                for (entry in network.interfaceAddresses) {
                    val address = entry.address
                    val broadcast = entry.broadcast
                    if (address !is Inet4Address || broadcast == null) continue
                    try {
                        DatagramSocket(null).use { udp ->
                            udp.broadcast = true
                            udp.bind(InetSocketAddress(address, 0))
                            udp.send(DatagramPacket(payload, payload.size, broadcast, DISCOVERY_PORT))
                            sent = true
                        }
                    } catch (_: Exception) {
                        // Try other active interfaces as well.
                    }
                }
            } catch (_: Exception) {
                // An interface can disappear while Wi-Fi is changing.
            }
        }

        // Some Android network stacks do not expose an interface broadcast address.
        if (!sent && running) {
            try {
                DatagramSocket().use { udp ->
                    udp.broadcast = true
                    val destination = InetAddress.getByName("255.255.255.255")
                    udp.send(DatagramPacket(payload, payload.size, destination, DISCOVERY_PORT))
                }
            } catch (_: Exception) { }
        }
    }

    @Synchronized fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    companion object { const val DISCOVERY_PORT = 8766 }
}
