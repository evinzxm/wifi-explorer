package com.evin.wifiexplorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StorageConnectionDialog(host: HostResult, onDismiss: () -> Unit) {
    val protocols = host.storageServices.map { it.protocol }.distinct()
    var protocol by remember(host.ip) { mutableStateOf(protocols.firstOrNull() ?: "SMB") }
    var username by remember(host.ip) { mutableStateOf("") }
    var password by remember(host.ip) { mutableStateOf("") }
    var domain by remember(host.ip) { mutableStateOf("") }
    var share by remember(host.ip) { mutableStateOf("") }
    var path by remember(host.ip) { mutableStateOf("/") }
    var fingerprint by remember(host.ip) { mutableStateOf("") }
    var anonymous by remember(host.ip) { mutableStateOf(true) }
    var entries by remember(host.ip) { mutableStateOf<List<RemoteEntry>?>(null) }
    var busy by remember(host.ip) { mutableStateOf(false) }
    var message by remember(host.ip) {
        mutableStateOf("Try guest/anonymous access first where the server permits it. SFTP always requires credentials.")
    }
    val scope = rememberCoroutineScope()

    fun connect() {
        busy = true
        message = if (anonymous && protocol != "SFTP") "Trying public guest access…" else "Connecting…"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    StorageBrowser.list(protocol, host.ip, username, password, domain, share, path, fingerprint, anonymous)
                }
                entries = result
                message = "Connected. ${result.size} entries found."
            } catch (e: Exception) {
                entries = null
                message = e.message ?: "Connection failed. This server may require credentials."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect to ${host.ip}") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Detected services: ${protocols.joinToString().ifBlank { "None" }}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    protocols.forEach { p ->
                        FilterChip(selected = protocol == p, onClick = {
                            protocol = p
                            anonymous = p != "SFTP"
                            entries = null
                            path = if (p == "SFTP") "." else "/"
                            message = if (p == "SFTP") "SFTP requires credentials and a verified host fingerprint."
                                else "Guest/anonymous access will be tried first."
                        }, label = { Text(p) })
                    }
                }
                if (protocol != "SFTP") {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = anonymous, onCheckedChange = {
                            anonymous = it
                            entries = null
                        })
                        Text(if (protocol == "SMB") "Try SMB Guest access" else "Try FTP Anonymous access")
                    }
                }
                if (!anonymous || protocol == "SFTP") {
                    OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (protocol == "SMB") {
                    OutlinedTextField(value = share, onValueChange = { share = it }, label = { Text("Share name (e.g. Shared)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (!anonymous) {
                        OutlinedTextField(value = domain, onValueChange = { domain = it }, label = { Text("Domain (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (protocol == "SFTP") {
                    OutlinedTextField(value = fingerprint, onValueChange = { fingerprint = it }, label = { Text("Verified host fingerprint (SHA256:...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Verify the server fingerprint using a trusted source before connecting.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Remote folder path") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(
                    enabled = !busy && (anonymous && protocol != "SFTP" || (username.isNotBlank() && password.isNotEmpty())) &&
                        (protocol != "SMB" || share.isNotBlank()) &&
                        (protocol != "SFTP" || fingerprint.startsWith("SHA256:")),
                    onClick = { connect() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "Connecting…" else if (anonymous && protocol != "SFTP") "Try public access / Refresh" else "Connect / Refresh") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(message, style = MaterialTheme.typography.bodySmall)
                entries?.let { files ->
                    Text("Contents of $path", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        path = parentRemotePath(path, protocol)
                        entries = null
                        connect()
                    }, enabled = path.trimEnd('/', '\\\\').isNotEmpty() && path != "/" && path != ".") {
                        Text("Up one folder")
                    }
                    files.forEach { entry ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = entry.isDirectory && !busy) {
                                path = childRemotePath(path, entry.name, protocol)
                                entries = null
                                connect()
                            }.padding(vertical = 7.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text((if (entry.isDirectory) "📁 " else "📄 ") + entry.name, modifier = Modifier.weight(1f))
                            if (!entry.isDirectory) Text(formatBytes(entry.size), style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

private fun parentRemotePath(path: String, protocol: String): String {
    val normalized = path.trimEnd('/', '\\\\')
    if (normalized.isBlank() || normalized == ".") return if (protocol == "SFTP") "." else "/"
    val parent = normalized.substringBeforeLast('/', "")
    return if (parent.isBlank()) if (protocol == "SFTP") "." else "/" else parent
}

private fun childRemotePath(path: String, name: String, protocol: String): String {
    val separator = if (protocol == "SMB") "\\\\" else "/"
    val base = path.trimEnd('/', '\\\\')
    return if (base.isBlank() || base == ".") name else "$base$separator$name"
}

private fun formatBytes(size: Long): String {
    if (size < 1024) return "$size B"
    val kb = size / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    return String.format("%.1f GB", mb / 1024.0)
}
