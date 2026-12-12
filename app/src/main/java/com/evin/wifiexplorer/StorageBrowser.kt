package com.evin.wifiexplorer

import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

data class RemoteEntry(val name: String, val isDirectory: Boolean, val size: Long = 0)

object StorageBrowser {
    fun list(
        protocol: String, host: String, username: String, password: String,
        domain: String, share: String, path: String, fingerprint: String = "",
        anonymous: Boolean = false
    ): List<RemoteEntry> = when (protocol) {
        "SMB" -> listSmb(host, username, password, domain, share, path, anonymous)
        "SFTP" -> listSftp(host, username, password, path, fingerprint)
        "FTP" -> listFtp(host, username, password, path, anonymous)
        else -> error("Unsupported protocol")
    }

    private fun listSmb(
        host: String, username: String, password: String, domain: String,
        share: String, path: String, anonymous: Boolean
    ): List<RemoteEntry> {
        require(share.isNotBlank()) { "Enter the SMB share name (for example: Shared)." }
        val client = SMBClient()
        client.connect(host).use { connection ->
            val auth = if (anonymous) AuthenticationContext.guest()
                else AuthenticationContext(username, password.toCharArray(), domain.ifBlank { null })
            val session = connection.authenticate(auth)
            (session.connectShare(share) as DiskShare).use { disk ->
                val folder = path.trim('/').replace('/', '\\\\')
                return disk.list(folder).filter { it.fileName != "." && it.fileName != ".." }.map {
                    val directory = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                    RemoteEntry(it.fileName, directory, it.endOfFile)
                }.sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }
    }

    private fun listSftp(
        host: String, username: String, password: String, path: String, fingerprint: String
    ): List<RemoteEntry> {
        require(username.isNotBlank() && password.isNotEmpty()) { "SFTP requires a username and password." }
        require(fingerprint.startsWith("SHA256:")) { "Enter the verified SHA256 host fingerprint before connecting." }
        val expected = fingerprint.trim().removePrefix("SHA256:")
        val ssh = SSHClient()
        ssh.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
                val actual = Base64.getEncoder().withoutPadding().encodeToString(digest)
                return MessageDigest.isEqual(actual.toByteArray(), expected.toByteArray())
            }
            override fun findExistingAlgorithms(hostname: String, port: Int): MutableList<String> = mutableListOf()
        })
        try {
            ssh.connect(host)
            ssh.authPassword(username, password)
            val sftp = ssh.newSFTPClient()
            try {
                return sftp.ls(path.ifBlank { "." })
                    .filter { it.name != "." && it.name != ".." }
                    .map { RemoteEntry(it.name, it.isDirectory, it.attributes.size) }
                    .sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            } finally {
                sftp.close()
            }
        } finally {
            ssh.disconnect()
            ssh.close()
        }
    }

    private fun listFtp(
        host: String, username: String, password: String, path: String, anonymous: Boolean
    ): List<RemoteEntry> {
        val ftp = FTPClient()
        try {
            ftp.connect(host, 21)
            check(FTPReply.isPositiveCompletion(ftp.replyCode)) { "FTP server rejected the connection: ${ftp.replyString}" }
            val loggedIn = if (anonymous) ftp.login("anonymous", "anonymous@")
                else ftp.login(username, password)
            check(loggedIn) { "FTP login failed: ${ftp.replyString}" }
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            val files = ftp.listFiles(path.ifBlank { "/" })
            check(FTPReply.isPositiveCompletion(ftp.replyCode)) { "FTP directory listing failed: ${ftp.replyString}" }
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
