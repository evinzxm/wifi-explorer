package com.evin.wifiexplorer

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class PortResult(val port: Int, val service: String)
data class StorageService(val name: String, val port: Int, val protocol: String)
data class HostResult(val ip: String, val ports: List<PortResult>) {
    val storageServices: List<StorageService>
        get() = buildList {
            if (ports.any { it.port == 445 || it.port == 139 }) add(StorageService("Windows / NAS share", 445, "SMB"))
            if (ports.any { it.port == 22 }) add(StorageService("Secure file transfer", 22, "SFTP"))
            if (ports.any { it.port == 21 }) add(StorageService("File transfer", 21, "FTP"))
        }
}
data class LocalSubnet(val localIp: String, val prefixLength: Int, val hosts: List<String>)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ExplorerScreen(applicationContext) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(context: Context) {
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready. Scan only networks you own or are authorized to assess.") }
    var results by remember { mutableStateOf(listOf<HostResult>()) }
    var selected by remember { mutableStateOf<HostResult?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = { TopAppBar(title = { Text("WiFi Explorer") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Text("Local network scanner", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(status, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                if (scanning) {
                    scanJob?.cancel()
                } else {
                    results = emptyList()
                    selected = null
                    scanning = true
                    scanJob = scope.launch {
                        try {
                            status = "Reading the active network subnet…"
                            val subnet = NetworkScanner.getSubnet(context)
                            status = "Discovering devices on ${subnet.localIp}/${subnet.prefixLength}…"
                            val pinged = NetworkScanner.pingHosts(subnet.hosts)
                            results = pinged.map { HostResult(it, emptyList()) }
                            status = "Stage 1/2: probing ${subnet.hosts.size} addresses for common TCP services…"
                            val common = NetworkScanner.scan(subnet.hosts, NetworkScanner.commonPorts) { done, total ->
                                status = "Stage 1/2: TCP discovery — $done / $total checks"
                            }

                            // TCP attempts populate the kernel neighbor (ARP) cache even when a
                            // device has no listening TCP service. Use valid ARP entries as an
                            // additional discovery signal instead of requiring ping or open ports.
                            val arpHosts = NetworkScanner.readArpHosts(subnet.hosts)
                            val activeHosts = (pinged + arpHosts + common.filterValues { it.isNotEmpty() }.keys)
                                .distinct().sorted()

                            results = activeHosts.map { HostResult(it, common[it].orEmpty().sortedBy { p -> p.port }) }
                            status = "Stage 2/2: checking all ports on ${activeHosts.size} discovered devices…"
                            if (activeHosts.isEmpty()) {
                                status = "No devices responded. Check Wi-Fi client isolation or guest-network settings."
                            } else {
                                val commonPortSet = NetworkScanner.commonPorts.toSet()
                                val remainingPorts = (1..65535).filterNot { it in commonPortSet }
                                val extra = NetworkScanner.scan(activeHosts, remainingPorts) { done, total ->
                                    status = "Stage 2/2: remaining ports — $done / $total checks"
                                }
                                results = activeHosts.map { host ->
                                    HostResult(host, (common[host].orEmpty() + extra[host].orEmpty())
                                        .distinctBy { it.port }.sortedBy { it.port })
                                }
                                status = "Scan complete: ${activeHosts.size} devices, ${results.sumOf { it.ports.size }} open TCP ports."
                            }
                        } catch (e: CancellationException) {
                            status = "Scan cancelled."
                            throw e
                        } catch (e: Exception) {
                            status = "Scan failed: ${e.message ?: "unknown error"}"
                        } finally {
                            scanning = false
                            scanJob = null
                        }
                    }
                }
            }) { Text(if (scanning) "Cancel scan" else "Scan network") }
            Spacer(Modifier.height(12.dp))
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(results) { host ->
                    ElevatedCard(Modifier.fillMaxWidth().clickable { selected = host }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(host.ip, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (host.storageServices.isNotEmpty()) {
                                    "Storage found: " + host.storageServices.joinToString { it.protocol }
                                } else if (host.ports.isEmpty()) {
                                    "Device responding · no open TCP ports found"
                                } else {
                                    host.ports.joinToString { "${it.port} · ${it.service}" }
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            selected?.let { host ->
                if (host.storageServices.isNotEmpty()) {
                    StorageConnectionDialog(host = host, onDismiss = { selected = null })
                } else {
                    AlertDialog(
                        onDismissRequest = { selected = null },
                        title = { Text("Device ${host.ip}") },
                        text = { Text("No SMB, SFTP or FTP storage service was detected.\n\n" +
                            host.ports.joinToString("\n") { "${it.port} — ${it.service}" }) },
                        confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } }
                    )
                }
            }
        }
    }
}

object NetworkScanner {
    val commonPorts = listOf(
        20, 21, 22, 23, 25, 53, 80, 110, 139, 143, 443, 445, 554, 587, 631,
        993, 995, 1433, 1883, 2049, 3306, 3389, 5000, 5432, 5900, 8000, 8080,
        8081, 8443, 8888, 9000, 9090
    )

    private val serviceNames = mapOf(
        20 to "FTP data (likely)", 21 to "FTP (likely)", 22 to "SSH/SFTP (likely)",
        23 to "Telnet (likely)", 25 to "SMTP (likely)", 53 to "DNS (likely)",
        80 to "HTTP (likely)", 110 to "POP3 (likely)", 139 to "NetBIOS (likely)",
        143 to "IMAP (likely)", 443 to "HTTPS (likely)", 445 to "SMB (likely)",
        554 to "RTSP (likely)", 587 to "SMTP submission (likely)", 631 to "IPP (likely)",
        993 to "IMAPS (likely)", 995 to "POP3S (likely)", 1433 to "MS SQL (likely)",
        1883 to "MQTT (likely)", 2049 to "NFS (likely)", 3306 to "MySQL (likely)",
        3389 to "RDP (likely)", 5000 to "Application service", 5432 to "PostgreSQL (likely)",
        5900 to "VNC (likely)", 8000 to "Application / HTTP", 8080 to "Application / HTTP",
        8081 to "Application / HTTP", 8443 to "Application / HTTPS",
        8888 to "Application / HTTP", 9000 to "Application service", 9090 to "Application / HTTP"
    )

    fun getSubnet(context: Context): LocalSubnet {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: error("No active network. Connect to Wi-Fi or Ethernet first.")
        val properties: LinkProperties = manager.getLinkProperties(network)
            ?: error("Could not read network details.")
        val link = properties.linkAddresses.firstOrNull { it.address is Inet4Address }
            ?: error("No IPv4 address found on the active network.")
        val address = link.address as Inet4Address
        val prefix = link.prefixLength
        require(prefix in 1..30) { "Unsupported subnet size: /$prefix." }

        val bytes = address.address
        val ipValue = bytes.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xff) }
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val networkAddress = ipValue and mask
        val broadcast = networkAddress or (mask xor 0xFFFFFFFFL)
        val count = broadcast - networkAddress - 1
        require(count in 1L..1022L) { "Subnet contains $count host addresses; this scanner currently supports up to 1,022." }

        val localIp = address.hostAddress ?: error("Unable to read local IP.")
        val hosts = (networkAddress + 1 until broadcast).mapNotNull { value ->
            val candidate = longToAddress(value).hostAddress
            if (candidate == localIp) null else candidate
        }
        return LocalSubnet(localIp, prefix, hosts)
    }

    private fun longToAddress(value: Long): InetAddress =
        InetAddress.getByAddress(byteArrayOf(
            (value shr 24).toByte(), (value shr 16).toByte(),
            (value shr 8).toByte(), value.toByte()
        ))

    suspend fun pingHosts(hosts: List<String>): List<String> = withContext(Dispatchers.IO) {
        val gate = Semaphore(64)
        coroutineScope {
            hosts.map { host ->
                async {
                    gate.withPermit {
                        try {
                            if (InetAddress.getByName(host).isReachable(250)) host else null
                        } catch (_: Exception) { null }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /**
     * Returns IPv4 neighbors with a completed ARP entry from the system neighbor table.
     * This is best-effort: Android versions/OEMs may restrict access to /proc/net/arp.
     */
    fun readArpHosts(subnetHosts: List<String>): List<String> {
        return try {
            val allowed = subnetHosts.toHashSet()
            File("/proc/net/arp").useLines { lines ->
                lines.drop(1).mapNotNull { line ->
                    val fields = line.trim().split(Regex("\\s+"))
                    if (fields.size < 4) return@mapNotNull null
                    val ip = fields[0]
                    val flags = fields[2].toIntOrNull(16) ?: 0
                    val mac = fields[3]
                    if (ip in allowed && flags != 0 && mac != "00:00:00:00:00:00") ip else null
                }.toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Fixed worker pool: avoids creating millions of coroutine jobs during a full-range scan.
    suspend fun scan(
        hosts: List<String>,
        ports: List<Int>,
        onProgress: suspend (Long, Long) -> Unit
    ): Map<String, List<PortResult>> = withContext(Dispatchers.IO) {
        if (hosts.isEmpty() || ports.isEmpty()) return@withContext emptyMap()
        val total = hosts.size.toLong() * ports.size.toLong()
        val next = AtomicLong(0)
        val finished = AtomicLong(0)
        val found = ConcurrentHashMap<String, MutableList<PortResult>>()

        coroutineScope {
            List(96) {
                launch {
                    while (isActive) {
                        val index = next.getAndIncrement()
                        if (index >= total) break
                        val host = hosts[(index / ports.size).toInt()]
                        val port = ports[(index % ports.size).toInt()]
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(host, port), 180)
                                found.computeIfAbsent(host) {
                                    Collections.synchronizedList(mutableListOf())
                                }.add(PortResult(port, serviceNames[port] ?: "Unknown TCP service"))
                            }
                        } catch (_: Exception) {
                            // Closed, filtered, or unreachable ports are not listed as open.
                        }
                        val count = finished.incrementAndGet()
                        if (count % 2000L == 0L || count == total) {
                            withContext(Dispatchers.Main) { onProgress(count, total) }
                        }
                    }
                }
            }.joinAll()
        }
        found.mapValues { (_, portsFound) -> synchronized(portsFound) { portsFound.toList() } }
    }
}