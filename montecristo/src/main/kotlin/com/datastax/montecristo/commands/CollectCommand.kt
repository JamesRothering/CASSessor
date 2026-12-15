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

package com.datastax.montecristo.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.Parameters
import com.datastax.montecristo.collect.CollectOptions
import com.datastax.montecristo.collect.CqlOptions
import com.datastax.montecristo.collect.DriverSchema
import com.datastax.montecristo.collect.LocalShell
import com.datastax.montecristo.collect.NodeCollector
import com.datastax.montecristo.collect.NodeResult
import com.datastax.montecristo.collect.NodeShell
import com.datastax.montecristo.collect.SshShell
import java.io.File
import java.nio.file.Paths
import java.time.LocalDateTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@Parameters(separators = "=", commandDescription = "Collect the diagnostics of a cluster from its nodes, over SSH or on this node (--local), " +
    "into the directory that the metrics and discovery commands read.")
class CollectCommand {

    @Parameter(description = "Directory to collect into, for example ~/ds-discovery/<issue>. The nodes go into its extracted/ folder.")
    var directory: String = ""

    @Parameter(names = ["--hosts"], description = "Comma separated nodes to collect from (names, addresses or ~/.ssh/config aliases)")
    var hosts: String = ""

    @Parameter(names = ["--hosts-file"], description = "File with one node per line (# comments allowed)")
    var hostsFile: String = ""

    @Parameter(names = ["--seed"], description = "One node: the others are found with nodetool status on it")
    var seed: String = ""

    @Parameter(names = ["--local"], description = "Collect this machine's node, without SSH")
    var local: Boolean = false

    @Parameter(names = ["--ssh-user"], description = "Remote user, when not the one in ~/.ssh/config")
    var sshUser: String? = null

    @Parameter(names = ["--ssh-option"], description = "Extra ssh argument, repeatable, e.g. --ssh-option=-i --ssh-option=~/.ssh/prod or --ssh-option=-J --ssh-option=bastion")
    var sshOptions: MutableList<String> = mutableListOf()

    @Parameter(names = ["--sudo"], description = "Retry a read that is refused with sudo -n (never prompts)")
    var sudo: Boolean = false

    @Parameter(names = ["--parallel"], description = "Nodes collected at the same time")
    var parallel: Int = 8

    @Parameter(names = ["--conf-dir"], description = "Directory of cassandra.yaml on the nodes, when it cannot be found from the running process")
    var confDir: String? = null

    @Parameter(names = ["--log-dir"], description = "Directory of system.log on the nodes, when it cannot be found from the running process")
    var logDir: String? = null

    @Parameter(names = ["--nodetool"], description = "Path of nodetool on the nodes")
    var nodetool: String? = null

    @Parameter(names = ["--nodetool-args"], description = "Arguments for every nodetool call, e.g. \"-u monitor -pwf /etc/cassandra/jmx.password\"")
    var nodetoolArgs: String = ""

    @Parameter(names = ["--cqlsh"], description = "Path of cqlsh on the nodes")
    var cqlsh: String? = null

    @Parameter(names = ["--cqlsh-args"], description = "Arguments for cqlsh, e.g. \"--ssl\" or \"--cqlshrc /home/me/.cassandra/cqlshrc\"")
    var cqlshArgs: String = ""

    @Parameter(names = ["--max-log-mb"], description = "Most megabytes of system.log files to copy from each node, newest first")
    var maxLogMegabytes: Long = 512

    @Parameter(names = ["--skip-logs"], description = "Do not copy logs")
    var skipLogs: Boolean = false

    @Parameter(names = ["--sstablemetadata"], description = "Path of sstablemetadata on the nodes, when it is not on the PATH or in the installation")
    var sstablemetadata: String? = null

    @Parameter(names = ["--skip-sstable-statistics"], description = "Do not read the sstable statistics (row counts, incremental repair)")
    var skipSSTableStatistics: Boolean = false

    @Parameter(names = ["--dsetool"], description = "DSE: path of dsetool on the nodes")
    var dsetool: String? = null

    @Parameter(names = ["--dsetool-args"], description = "DSE: arguments for dsetool, e.g. \"-l monitor -p secret\" (dsetool's options, not nodetool's)")
    var dsetoolArgs: String = ""

    @Parameter(names = ["--skip-schema"], description = "Do not collect the schema")
    var skipSchema: Boolean = false

    @Parameter(names = ["--cql-user"], description = "User for reading the schema over CQL from this machine, when cqlsh on the nodes does not work")
    var cqlUser: String? = null

    @Parameter(names = ["--cql-password-file"], description = "File on this machine holding the password of --cql-user")
    var cqlPasswordFile: String? = null

    @Parameter(names = ["--cql-ssl"], description = "Use TLS for CQL from this machine (trust store from -Djavax.net.ssl.trustStore in JAVA_OPTS)")
    var cqlSsl: Boolean = false

    @Parameter(names = ["--cql-port"], description = "CQL port, when not native_transport_port in cassandra.yaml")
    var cqlPort: Int? = null

    fun execute() {
        if (directory.isBlank()) {
            System.err.println("Give the directory to collect into.")
            exitProcess(2)
        }
        val base = Paths.get(directory).toAbsolutePath().toFile()
        val options = CollectOptions(confDir, logDir, nodetool, nodetoolArgs, cqlsh, cqlshArgs, maxLogMegabytes, skipLogs,
            sstablemetadata = sstablemetadata, skipSSTableStatistics = skipSSTableStatistics, dsetool = dsetool, dsetoolArgs = dsetoolArgs)
        val cql = CqlOptions(cqlUser, cqlPasswordFile, cqlSsl, cqlPort)
        val results = Collector(base, options, skipSchema, parallel, cql, progress = { println(it) }).collect(shells(options))
        println(Collector.summary(results))
        if (results.none { it.ok }) exitProcess(1)
    }

    private fun shells(options: CollectOptions): List<NodeShell> {
        if (local) return listOf(LocalShell(sudo))
        val explicit = (hosts.split(",") + (if (hostsFile.isNotBlank()) File(hostsFile).readLines() else emptyList()))
            .map { it.substringBefore("#").trim() }
            .filter { it.isNotEmpty() }
        val all = if (seed.isNotBlank()) {
            val seedShell = ssh(seed)
            val found = Collector.discover(seedShell, options)
            if (found.isEmpty()) {
                System.err.println("No nodes found with nodetool status on $seed: ${Collector.whyNoNodes(seedShell)}")
                exitProcess(1)
            }
            println("Found ${found.size} nodes from $seed: ${found.joinToString(", ")}")
            explicit + found
        } else explicit
        if (all.isEmpty()) {
            System.err.println("Give the nodes with --hosts, --hosts-file or --seed, or use --local on a node.")
            exitProcess(2)
        }
        return all.distinct().map { ssh(it) }
    }

    private fun ssh(host: String) = SshShell(host, sshUser, sshOptions, sudo)
}

/** Collects a set of nodes into `<base>/extracted/<hostname>/`, and the schema into `<base>/schema.cql`. */
class Collector(
    private val base: File,
    private val options: CollectOptions,
    private val skipSchema: Boolean = false,
    private val parallel: Int = 8,
    private val cql: CqlOptions = CqlOptions(),
    private val progress: (String) -> Unit = {},
    /** Reads the schema over CQL; replaceable in tests. Returns null on success, or why it failed. */
    private val driverSchema: (List<java.net.InetSocketAddress>, CqlOptions, File) -> String? = DriverSchema::collect
) {
    private val usedFolders = mutableSetOf<String>()

    /** A folder for the node. The analysis takes the hostname from the folder name, up to the first `_`. */
    @Synchronized
    internal fun folderFor(hostname: String): File {
        val clean = hostname.replace(Regex("[^A-Za-z0-9.-]"), "-").ifBlank { "node" }
        var name = clean
        var i = 2
        while (!usedFolders.add(name)) name = "$clean-${i++}"
        return File(base, "extracted/$name")
    }

    fun collect(shells: List<NodeShell>): List<NodeResult> {
        File(base, "extracted").mkdirs()
        val started = LocalDateTime.now()
        val pool = Executors.newFixedThreadPool(parallel.coerceIn(1, 64))
        val collectors = mutableListOf<Pair<NodeCollector, NodeResult>>()
        val futures = shells.map { shell ->
            pool.submit<Pair<NodeCollector, NodeResult>> {
                val collector = NodeCollector(shell, options, progress)
                progress("${shell.target}: collecting")
                val hostname = collector.hostname()
                val result = if (hostname == null) {
                    NodeResult(shell.target, null, emptyList(), "cannot run commands on ${shell.target} (ssh in batch mode: check keys and known_hosts)")
                } else {
                    collector.collect(folderFor(hostname))
                }
                progress("${shell.target}: ${if (result.ok) "done, ${result.failed.size} steps failed" else result.error}")
                collector to result
            }
        }
        futures.forEach { collectors.add(it.get()) }
        pool.shutdown()
        pool.awaitTermination(1, TimeUnit.MINUTES)

        if (!skipSchema) {
            val schema = File(base, "schema.cql")
            val reached = collectors.filter { it.second.ok }.map { it.first }
            val withCqlsh = reached.any { it.collectSchema(schema) }
            val how = if (withCqlsh) "with cqlsh" else {
                // cqlsh on the nodes did not work (missing, no Python, or the 4.1 cqlsh on Python 3.12+): the driver, from here
                progress("schema: cqlsh did not work on any node, reading it over CQL from this machine")
                val error = driverSchema(reached.flatMap { it.cqlAddresses(cql.port) }.distinct(), cql, schema)
                if (error == null) "over CQL from this machine" else {
                    schema.delete()
                    progress("schema: CQL from this machine failed: $error (give --cql-user/--cql-password-file/--cql-ssl, or check that the CQL port is reachable)")
                    null
                }
            }
            progress(if (how != null) "schema: collected $how" else "schema: NOT collected; the analysis needs it, put it in ${schema.path} (cqlsh -e 'DESCRIBE SCHEMA')")
        }
        val results = collectors.map { it.second }
        File(base, "collection-summary.txt").writeText("CASSessor collection started $started, finished ${LocalDateTime.now()}\n\n${summary(results)}\n")
        return results
    }

    companion object {
        /** The addresses of the nodes of the cluster, from nodetool status on one node. */
        fun discover(shell: NodeShell, options: CollectOptions): List<String> =
            NodeCollector(shell, options).nodetoolStatus()?.let { parseStatusAddresses(it) } ?: emptyList()

        /** Why [discover] found no nodes: the node cannot be reached (with ssh's own message), or nodetool gave no nodes. */
        fun whyNoNodes(shell: NodeShell): String {
            val out = File.createTempFile("cassessor", ".probe")
            try {
                val probe = shell.run("true", out, 30)
                if (!probe.ok) return "cannot run a command there: " + (probe.stderr.lines().lastOrNull { it.isNotBlank() }?.trim() ?: "exit ${probe.exitCode}")
            } finally {
                out.delete()
            }
            return "nodetool status listed no nodes (is Cassandra running there? --nodetool, --nodetool-args)"
        }

        internal fun parseStatusAddresses(status: String): List<String> =
            status.lines().mapNotNull { Regex("^[UD][NLJM]\\s+(\\S+)").find(it.trim())?.groupValues?.get(1) }

        fun summary(results: List<NodeResult>): String = results.joinToString("\n") { r ->
            when {
                !r.ok -> "FAILED   ${r.target}: ${r.error}"
                r.failed.isEmpty() -> "OK       ${r.target} -> ${r.folder?.name}"
                else -> "PARTIAL  ${r.target} -> ${r.folder?.name}: ${r.failed.size} of ${r.steps.size} steps failed, see ${r.folder?.name}/collection.log"
            }
        }
    }
}
