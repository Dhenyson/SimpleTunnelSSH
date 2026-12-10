package com.simpletunnelssh.android.core.services

import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelGroup

object SshCommandBuilder {
    /**
     * [managedKeyPath] is the resolved path of the app-managed private key; it is only used when
     * [SshConnectionProfile.useManagedKey] is true (and then the custom identity file is ignored).
     */
    fun buildArguments(
        connection: SshConnectionProfile,
        groups: List<TunnelGroup>,
        managedKeyPath: String? = null,
    ): List<String> {
        val arguments = mutableListOf("-N", "-T", "-p", connection.port.toString())
        val flattenedPorts = groups
            .asSequence()
            .filter { it.isEnabled }
            .flatMap { group ->
                group.ports.asSequence()
                    .filter { it.isEnabled }
                    .map { port -> Triple(port.localPort, port.remoteHost, port.remotePort) }
            }
            .sortedWith(
                compareBy<Triple<Int, String, Int>>(
                    { it.first },
                    { it.second.lowercase() },
                    { it.third },
                ),
            )
            .toList()

        flattenedPorts.forEach { port ->
            arguments += listOf("-L", "${port.first}:${port.second}:${port.third}")
        }

        arguments += listOf(
            "-o", "ExitOnForwardFailure=yes",
            "-o", "ServerAliveInterval=60",
            "-o", "ServerAliveCountMax=3",
            "-o", "TCPKeepAlive=yes",
            "-o", "ConnectTimeout=10",
            "-o", "StrictHostKeyChecking=accept-new",
            "-o", "LogLevel=DEBUG1",
        )

        if (connection.useManagedKey) {
            if (!managedKeyPath.isNullOrBlank()) {
                arguments += listOf("-i", managedKeyPath.trim(), "-o", "IdentitiesOnly=yes")
            }
        } else if (connection.identityFilePath.trim().isNotEmpty()) {
            arguments += listOf("-i", connection.identityFilePath.trim())
        }

        arguments += "${connection.userName.trim()}@${connection.host.trim()}"
        return arguments
    }
}
