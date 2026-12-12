package com.evin.wifiexplorer

import android.content.Context
import android.net.wifi.WifiManager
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class PortResult(val port: Int, val service: String)
data class HostResult(val ip: String, val ports: List<PortResult>)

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
    var status by remember { mutableStateOf("Ready. Scan only networks you are authorized to test.") }
    var results by remember { mutableStateOf(listOf<HostResult>()) }
    var selected by remember { mutableStateOf<HostResult?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = { TopAppBar(title = { Text("WiFi Explorer") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Text("Local network scanner", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(status, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Button(enabled = !scanning, onClick = {
                scope.launch {
                    scanning = true
                    results = emptyList()
                    selected = null
                    try {
                        status = "Discovering local devices…"
                        val hosts = withContext(Dispatchers.IO) { NetworkScanner.discover(context) }
                        results = hosts.map { HostResult(it, emptyList()) }
                        status = "Found ${hosts.size} responding hosts. Scanning common TCP ports…"
                        val commonResults = NetworkScanner.scanHosts(hosts, NetworkScanner.commonPorts)
                        results = commonResults
                        status = "Common ports checked. Scanning remaining TCP ports 1–65535…"
                        results = NetworkScanner.scanRemaining(hosts, commonResults)
                        status = "Full TCP scan complete. Open ports: ${results.sumOf { it.ports.size }}"
                    } catch (e: CancellationException) {
                        status = "Scan cancelled."
                    } catch (e: Exception) {
                        status = "Scan failed: ${e.message ?: "unknown error"}"
                    } finally { scanning = false }
                }
            }) { Text(if (scanning) "Scanning…" else "Scan network") }
            if (scanning) { Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            Spacer(Modifier.height(12.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results) { host ->
                    ElevatedCard(Modifier.fillMaxWidth().clickable { selected = host }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(host.ip, style = MaterialTheme.typography.titleMedium)
                            Text(if (host.ports.isEmpty()) "No open TCP ports found" else
                                host.ports.joinToString { "${it.port} · ${it.service}" },
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            selected?.let { host ->
                AlertDialog(onDismissRequest = { selected = null },
                    title = { Text("Device ${host.ip}") },
                    text = { Text(if (host.ports.isEmpty()) "No open TCP ports discovered." else host.ports.joinToString("\n") { "${it.port} — ${it.service}" }) },
                    confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } })
            }
        }
    }
}

object NetworkScanner {
    val commonPorts = listOf(20,21,22,23,25,53,80,110,139,143,443,445,554,587,631,993,995,1433,1883,2049,3306,3389,5000,5432,5900,8000,8080,8081,8443,8888,9000,9090)

    private val labels = mapOf(
        20 to "FTP data", 21 to "FTP", 22 to "SSH (SFTP-capable)", 23 to "Telnet",
        25 to "SMTP", 53 to "DNS", 80 to "HTTP", 110 to "POP3", 139 to "NetBIOS",
        143 to "IMAP", 443 to "HTTPS", 445 to "SMB", 554 to "RTSP", 587 to "SMTP submission",
        631 to "IPP", 993 to "IMAPS", 995 to "POP3S", 1433 to "MS SQL", 1883 to "MQTT",
        2049 to "NFS", 3306 to "MySQL", 3389 to "RDP", 5000 to "HTTP/app",
        5432 to "PostgreSQL", 5900 to "VNC", 8000 to "HTTP/app", 8080 to "HTTP/app",
        8081 to "HTTP/app", 8443 to "HTTPS/app", 8888 to "HTTP/app", 9000 to "Service",
        9090 to "HTTP/app"
    )

    @Suppress("DEPRECATION")
    fun discover(context: Context): List<String> {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ip = wifi.connectionInfo.ipAddress
        if (ip == 0) throw IllegalStateException("Connect to Wi-Fi first.")
        val prefix = ip and 0xFF
        val base = ip and 0xFFFFFF00
        return (1..254).mapNotNull { host ->
            val value = base or host
            val address = InetAddress.getByAddress(byteArrayOf(
                (value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(),
                ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte()
            ))
            try { if (address.isReachable(250)) address.hostAddress else null } catch (_: Exception) { null }
        }
    }

    suspend fun scanHosts(hosts: List<String>, ports: List<Int>): List<HostResult> = coroutineScope {
        hosts.map { host -> async(Dispatchers.IO) { HostResult(host, scanPorts(host, ports)) } }.awaitAll()
    }

    suspend fun scanRemaining(hosts: List<String>, previous: List<HostResult>): List<HostResult> = coroutineScope {
        val old = previous.associateBy { it.ip }
        hosts.map { host -> async(Dispatchers.IO) {
            val known = old[host]?.ports.orEmpty().map { it.port }.toSet()
            val remaining = (1..65535).filterNot { it in commonPorts || it in known }
            HostResult(host, (old[host]?.ports.orEmpty() + scanPorts(host, remaining)).distinctBy { it.port }.sortedBy { it.port })
        } }.awaitAll()
    }

    private suspend fun scanPorts(host: String, ports: List<Int>): List<PortResult> = coroutineScope {
        val gate = Semaphore(48)
        ports.map { port -> async(Dispatchers.IO) {
            gate.withPermit {
                try {
                    Socket().use { socket -> socket.connect(InetSocketAddress(host, port), 180) }
                    PortResult(port, labels[port] ?: "Unknown TCP")
                } catch (_: Exception) { null }
            }
        } }.awaitAll().filterNotNull()
    }
}