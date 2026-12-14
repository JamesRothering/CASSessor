/*
 * Copyright CASSessor contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.datastax.montecristo.collect

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The outcome of one shell script run on a node. */
data class ShellResult(val exitCode: Int, val stderr: String, val timedOut: Boolean = false) {
    val ok get() = exitCode == 0 && !timedOut
}

/**
 * Runs shell scripts on one Cassandra node, either on this machine ([LocalShell]) or over SSH ([SshShell]).
 * The output of a script goes straight to a file, so that large outputs (logs, JMX dumps) are never held in memory
 * and a process cannot block on a full pipe.
 */
interface NodeShell {
    /** A short description of where the scripts run, for messages. */
    val target: String

    /** Whether a script that fails for lack of privileges may be retried with `sudo -n`. */
    val sudoAllowed: Boolean

    /** The node's name or address as this machine reaches it, for connecting over CQL, or null when unknown. */
    val address: String?

    /** Runs [script] with `sh`, writing its standard output to [output]. */
    fun run(script: String, output: File, timeoutSeconds: Long = 120, sudo: Boolean = false): ShellResult

    /** Runs [script] and returns its standard output, or null when it fails. For small outputs only. */
    fun capture(script: String, timeoutSeconds: Long = 60, sudo: Boolean = false): String? {
        val tmp = Files.createTempFile("cassessor", ".out").toFile()
        try {
            val result = run(script, tmp, timeoutSeconds, sudo)
            return if (result.ok) tmp.readText() else null
        } finally {
            tmp.delete()
        }
    }
}

/** Quotes [value] as one word for a POSIX shell. */
fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

/** Adds the system directories that a non-login shell may not have to the PATH, ahead of the script. */
internal fun withSystemPath(script: String) = "PATH=\"\$PATH:/sbin:/usr/sbin:/usr/local/bin:/usr/local/sbin\"; export PATH; $script"

/** Wraps [script] for `sudo -n`, which fails instead of prompting when a password would be needed. */
internal fun asSudo(script: String) = "sudo -n sh -c ${shellQuote(script)}"

/** Runs a command line, sending its standard output to [output]. */
internal fun runProcess(command: List<String>, output: File, timeoutSeconds: Long): ShellResult {
    output.parentFile?.mkdirs()
    val stderrFile = Files.createTempFile("cassessor", ".err").toFile()
    try {
        // streams copied by threads, not ProcessBuilder redirects, which the Kotlin compile of this project does not resolve
        val process = Runtime.getRuntime().exec(command.toTypedArray())
        process.outputStream.close()
        val copyOut = Thread { process.inputStream.use { input -> output.outputStream().use { input.copyTo(it) } } }
        val copyErr = Thread { process.errorStream.use { input -> stderrFile.outputStream().use { input.copyTo(it) } } }
        copyOut.isDaemon = true
        copyErr.isDaemon = true
        copyOut.start()
        copyErr.start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            copyOut.join(5000)
            copyErr.join(5000)
            return ShellResult(-1, "timed out after ${timeoutSeconds}s", timedOut = true)
        }
        copyOut.join()
        copyErr.join()
        return ShellResult(process.exitValue(), stderrFile.readText().trim())
    } finally {
        stderrFile.delete()
    }
}

/** Runs scripts on this machine, for collecting on the node itself (`collect --local`). */
class LocalShell(override val sudoAllowed: Boolean = false) : NodeShell {
    override val target = "localhost"
    override val address = "127.0.0.1"

    override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean): ShellResult {
        val full = withSystemPath(script)
        val wrapped = if (sudo) asSudo(full) else full
        return runProcess(listOf("sh", "-c", wrapped), output, timeoutSeconds)
    }
}

/**
 * Runs scripts on a node over SSH with the system `ssh` client, so that `~/.ssh/config`, the agent, jump hosts and
 * known hosts work as they do for the operator. Batch mode: a host that would ask for a password or to accept an
 * unknown host key fails instead of hanging.
 *
 * @param host the host as `ssh` takes it: a name, an address or an alias from `~/.ssh/config`
 * @param user the remote user, or null for the one ssh would use
 * @param extraOptions further `ssh` arguments, for example `-i key` or `-J jumphost`
 */
class SshShell(
    private val host: String,
    private val user: String? = null,
    private val extraOptions: List<String> = emptyList(),
    override val sudoAllowed: Boolean = false,
    private val connectTimeoutSeconds: Int = 15
) : NodeShell {
    override val target = if (user == null) host else "$user@$host"

    /** The real host name of an alias from `~/.ssh/config`, as `ssh -G` resolves it. */
    override val address: String? by lazy {
        val out = java.nio.file.Files.createTempFile("cassessor", ".ssh").toFile()
        try {
            val result = runProcess(listOf("ssh", "-G") + extraOptions + listOf(target), out, 15)
            (if (result.ok) out.readLines().firstOrNull { it.startsWith("hostname ") }?.substringAfter(" ")?.trim() else null) ?: host
        } finally {
            out.delete()
        }
    }

    internal fun command(script: String, sudo: Boolean): List<String> {
        val full = withSystemPath(script)
        val remote = "sh -c ${shellQuote(if (sudo) asSudo(full) else full)}"
        return listOf("ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=$connectTimeoutSeconds", "-o", "ServerAliveInterval=30") +
            extraOptions + listOf(target, remote)
    }

    override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean): ShellResult =
        runProcess(command(script, sudo), output, timeoutSeconds)
}
