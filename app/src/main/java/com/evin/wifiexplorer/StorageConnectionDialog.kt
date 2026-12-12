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
    var entries by remember(host.ip) { mutableStateOf<List<RemoteEntry>?>(null) }
    var busy by remember(host.ip) { mutableStateOf(false) }
    var message by remember(host.ip) { mutableStateOf("Enter credentials for a share or server account you are authorized to access.") }
    val scope = rememberCoroutineScope()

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
                            entries = null
                            path = "/"
                            message = "Enter the credentials for $p."
                        }, label = { Text(p) })
                    }
                }
                OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true)
                OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                if (protocol == "SMB") {
                    OutlinedTextField(value = share, onValueChange = { share = it }, label = { Text("Share name (e.g. Shared)") }, singleLine = true)
                    OutlinedTextField(value = domain, onValueChange = { domain = it }, label = { Text("Domain (optional)") }, singleLine = true)
                }
                if (protocol == "SFTP") {
                    OutlinedTextField(value = fingerprint, onValueChange = { fingerprint = it }, label = { Text("Verified host fingerprint (SHA256:...)") }, singleLine = true)
                    Text("For security, SFTP requires you to verify the server fingerprint using a trusted source before connecting.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Remote folder path") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(
                    enabled = !busy && username.isNotBlank() && password.isNotEmpty() &&
                        (protocol != "SMB" || share.isNotBlank()) &&
                        (protocol != "SFTP" || fingerprint.startsWith("SHA256:")),
                    onClick = {
                        busy = true
                        message = "Connecting…"
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    StorageBrowser.list(protocol, host.ip, username, password, domain, share, path, fingerprint)
                                }
                                entries = result
                                message = "Connected. ${result.size} entries found."
                            } catch (e: Exception) {
                                entries = null
                                message = e.message ?: "Connection failed."
                            } finally { busy = false }
                        }
                    }
                ) { Text(if (busy) "Connecting…" else "Connect / Refresh") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(message, style = MaterialTheme.typography.bodySmall)
                entries?.let { files ->
                    Text("Contents of $path", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        path = parentRemotePath(path, protocol)
                        entries = null
                    }, enabled = path.trimEnd('/', '\\').isNotEmpty() && path != "/" && path != ".") {
                        Text("Up one folder")
                    }
                    files.forEach { entry ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = entry.isDirectory && !busy) {
                                path = childRemotePath(path, entry.name, protocol)
                                entries = null
                                busy = true
                                scope.launch {
                                    try {
                                        val result = withContext(Dispatchers.IO) {
                                            StorageBrowser.list(protocol, host.ip, username, password, domain, share, path, fingerprint)
                                        }
                                        entries = result
                                        message = "Folder opened."
                                    } catch (e: Exception) {
                                        message = e.message ?: "Could not open folder."
                                    } finally { busy = false }
                                }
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
    val normalized = path.trimEnd('/', '\\')
    if (normalized.isBlank() || normalized == ".") return if (protocol == "SFTP") "." else "/"
    val parent = normalized.substringBeforeLast('/', "")
    return if (parent.isBlank()) if (protocol == "SFTP") "." else "/" else parent
}

private fun childRemotePath(path: String, name: String, protocol: String): String {
    val separator = if (protocol == "SMB") "\\" else "/"
    val base = path.trimEnd('/', '\\')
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
