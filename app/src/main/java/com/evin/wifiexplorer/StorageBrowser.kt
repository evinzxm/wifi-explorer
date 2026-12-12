package com.evin.wifiexplorer

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient

data class RemoteEntry(val name: String, val isDirectory: Boolean, val size: Long = 0)

object StorageBrowser {
    fun list(protocol: String, host: String, username: String, password: String,
             domain: String, share: String, path: String, fingerprint: String = ""): List<RemoteEntry> {
        return when (protocol) {
            "SMB" -> listSmb(host, username, password, domain, share, path)
            "SFTP" -> listSftp(host, username, password, path, fingerprint)
            "FTP" -> listFtp(host, username, password, path)
            else -> error("Unsupported protocol")
        }
    }

    private fun listSmb(host: String, username: String, password: String,
                        domain: String, share: String, path: String): List<RemoteEntry> {
        require(share.isNotBlank()) { "Enter the SMB share name (for example: Shared)." }
        val client = SMBClient()
        client.connect(host).use { connection ->
            val auth = AuthenticationContext(username, password.toCharArray(), domain.ifBlank { null })
            val session = connection.authenticate(auth)
            (session.connectShare(share) as DiskShare).use { disk ->
                val folder = path.trim('/').replace('/', '\\')
                return disk.list(folder).filter { it.fileName != "." && it.fileName != ".." }.map {
                    val directory = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                    RemoteEntry(it.fileName, directory, it.endOfFile)
                }.sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }
    }

    private fun listSftp(host: String, username: String, password: String, path: String): List<RemoteEntry> {
        val ssh = SSHClient()
        // Do not silently trust unknown host keys. User must verify the host fingerprint out of band.
        throw IllegalStateException("SFTP host-key verification is required before connecting. Add the server fingerprint in the next setup step.")
    }

    private fun listFtp(host: String, username: String, password: String, path: String): List<RemoteEntry> {
        val ftp = FTPClient()
        try {
            ftp.connect(host, 21)
            check(ftp.login(username, password)) { "FTP login failed: ${ftp.replyString}" }
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            val files = ftp.listFiles(path.ifBlank { "/" })
            check(ftp.isPositiveCompletion) { "FTP directory listing failed: ${ftp.replyString}" }
            return files.filter { it.name != "." && it.name != ".." }.map {
                RemoteEntry(it.name, it.isDirectory, it.size)
            }.sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        } finally {
            if (ftp.isConnected) {
                try { ftp.logout() } catch (_: Exception) { }
                try { ftp.disconnect() } catch (_: Exception) { }
            }
        }
    }
}
