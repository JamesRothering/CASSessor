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

import org.yaml.snakeyaml.Yaml
import java.io.File
import java.net.InetSocketAddress
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class CollectOptions(
    val confDir: String? = null,
    val logDir: String? = null,
    val nodetool: String? = null,
    /** Extra arguments for every nodetool call, for example `-u user -pwf /path/to/password/file`. */
    val nodetoolArgs: String = "",
    val cqlsh: String? = null,
    /** Extra arguments for cqlsh, for example `--ssl` or `--cqlshrc /path`. */
    val cqlshArgs: String = "",
    val maxLogMegabytes: Long = 512,
    val skipLogs: Boolean = false,
    /** The node's sstablemetadata, when it is not found on the PATH or in the installation. */
    val sstablemetadata: String? = null,
    val skipSSTableStatistics: Boolean = false,
    /** DSE: dsetool, and extra arguments for it, for example `-l user -p password` (dsetool's own options, not nodetool's). */
    val dsetool: String? = null,
    val dsetoolArgs: String = "",
    val commandTimeoutSeconds: Long = 120,
    val longCommandTimeoutSeconds: Long = 900
)

/** What one step of a collection did, kept in the node's `collection.log`. */
data class StepRecord(val file: String, val ok: Boolean, val detail: String)

data class NodeResult(val target: String, val folder: File?, val steps: List<StepRecord>, val error: String? = null) {
    val failed get() = steps.filter { !it.ok }
    val ok get() = error == null
}

/**
 * Collects the files of one node in the layout that the analysis reads (see [com.datastax.montecristo.fileLoaders.Artifacts]):
 * `nodetool/`, `conf/`, `logs/`, `os/`, `storage/`, `cloud/` and the JMX dump. Every step is independent: a step that fails
 * is recorded and the collection goes on, so that one missing tool or permission costs one section of the report, not the run.
 *
 * Nothing is installed on the node and nothing on it is changed. All commands only read.
 */
class NodeCollector(private val shell: NodeShell, private val options: CollectOptions, private val progress: (String) -> Unit = {}) {

    private val steps = mutableListOf<StepRecord>()
    private lateinit var nodeDir: File

    var process: CassandraProcess? = null
        private set
    var confDir: String? = null
        private set
    var nodetool: String? = null
        private set
    var cassandraYaml: Map<String, Any?> = emptyMap()
        private set

    /** Finds the node's hostname, or null when the node cannot be reached. */
    fun hostname(): String? = shell.capture("hostname", options.commandTimeoutSeconds)?.trim()?.ifBlank { null }

    /**
     * Collects into [folder], which the caller has chosen (one folder per node under `extracted/`).
     */
    fun collect(folder: File): NodeResult {
        nodeDir = folder
        nodeDir.mkdirs()
        try {
            collectProcess()
            collectConfiguration()
            collectNodetool()
            collectOs()
            collectStorage()
            if (!options.skipLogs) collectLogs()
            if (!options.skipSSTableStatistics) collectSSTableStatistics()
            collectSearchCores()
            collectCloud()
        } catch (e: Exception) {
            record("(collector)", false, "stopped: ${e.message}")
        }
        File(nodeDir, "collection.log").writeText(
            "# CASSessor collection of ${shell.target}\n" +
                steps.joinToString("\n") { "${if (it.ok) "OK  " else "FAIL"} ${it.file}  ${it.detail}" } + "\n"
        )
        return NodeResult(shell.target, nodeDir, steps.toList())
    }

    private fun record(file: String, ok: Boolean, detail: String) {
        steps.add(StepRecord(file, ok, detail))
        if (!ok) progress("${shell.target}: $file: $detail")
    }

    /**
     * Runs [script] into [relativePath]. A failed step leaves no file, so that the analysis reports the file as missing,
     * unless [keepPartial] is set and there was output (sysctl -a and df fail on single unreadable entries).
     */
    internal fun step(
        relativePath: String,
        script: String,
        timeoutSeconds: Long = options.commandTimeoutSeconds,
        trySudo: Boolean = false,
        keepPartial: Boolean = false,
        redact: ((String) -> String)? = null
    ): Boolean {
        val out = File(nodeDir, relativePath)
        var result = shell.run(script, out, timeoutSeconds)
        if (!result.ok && trySudo && shell.sudoAllowed) {
            result = shell.run(script, out, timeoutSeconds, sudo = true)
        }
        val hasOutput = out.isFile && out.length() > 0
        val kept = result.ok || (keepPartial && hasOutput && !result.timedOut)
        if (!kept || !hasOutput) {
            out.delete()
            record(relativePath, false, if (result.ok) "no output" else "exit ${result.exitCode}: ${result.stderr.lines().firstOrNull() ?: ""}")
            return false
        }
        if (redact != null) Redactor.redactFile(out, redact)
        record(relativePath, true, if (result.ok) "" else "partial, exit ${result.exitCode}")
        return true
    }

    private fun copy(relativePath: String, remotePath: String, redact: ((String) -> String)? = null, timeoutSeconds: Long = options.commandTimeoutSeconds) =
        step(relativePath, "cat ${shellQuote(remotePath)}", timeoutSeconds, trySudo = true, redact = redact)

    /** The first of [candidates] that holds [fileName], or null. */
    private fun firstDirectoryWith(fileName: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val script = "for d in ${candidates.distinct().joinToString(" ") { shellQuote(it) }}; do " +
            "if [ -e \"\$d/$fileName\" ]; then echo \"\$d\"; exit 0; fi; done; exit 1"
        return (shell.capture(script) ?: if (shell.sudoAllowed) shell.capture(script, sudo = true) else null)?.trim()?.ifBlank { null }
    }

    private fun collectProcess() {
        collectProcessOnly()
        if (process == null) record("(cassandra process)", false, "no running Cassandra or DSE process found, using the default locations")
        step("os/ps-aux", "ps auxww", redact = Redactor::commandLines)
    }

    private fun collectProcessOnly() {
        val ps = shell.capture("ps -eo pid=,user=,args=")
        process = ps?.let { CassandraProcess.parse(it) }?.let { p ->
            val cwd = "readlink /proc/${p.pid}/cwd"
            val dir = (shell.capture(cwd) ?: if (shell.sudoAllowed) shell.capture(cwd, sudo = true) else null)?.trim()?.ifBlank { null }
            p.copy(workingDirectory = dir)
        }
    }

    private fun collectConfiguration() {
        val p = process
        confDir = options.confDir ?: firstDirectoryWith("cassandra.yaml", p?.configDirectoryCandidates()
            ?: listOf("/etc/cassandra", "/etc/cassandra/conf", "/etc/dse/cassandra"))
        val dir = confDir
        if (dir == null) {
            record("conf/cassandra.yaml", false, "cassandra.yaml not found, give --conf-dir")
        } else {
            if (copy("conf/cassandra.yaml", "$dir/cassandra.yaml", Redactor::yaml)) {
                cassandraYaml = try {
                    @Suppress("UNCHECKED_CAST")
                    (Yaml().load<Any>(File(nodeDir, "conf/cassandra.yaml").readText()) as? Map<String, Any?>) ?: emptyMap()
                } catch (e: Exception) {
                    emptyMap()
                }
            }
            copy("conf/logback.xml", "$dir/logback.xml")
            copy("conf/cassandra-env.sh", "$dir/cassandra-env.sh", Redactor::commandLines)
            val jvmOptions = shell.capture("cd ${shellQuote(dir)} && ls -1 jvm*.options")?.lines()?.filter { it.isNotBlank() } ?: emptyList()
            jvmOptions.forEach { copy("conf/$it", "$dir/$it", Redactor::commandLines) }
        }
        // a DSE package keeps dse.yaml beside the cassandra directory (/etc/dse), a tarball in resources/dse/conf
        val dseDir = firstDirectoryWith("dse.yaml", listOfNotNull(dir, dir?.let { "$it/.." }) + (p?.dseConfigDirectoryCandidates() ?: listOf("/etc/dse")))
        if (dseDir != null) copy("conf/dse.yaml", "$dseDir/dse.yaml", Redactor::yaml)
    }

    /**
     * Sets JAVA_HOME, when the session has none, to the Java that runs the node: a non-interactive SSH session does not have the
     * environment that the service was started with, and nodetool, sstablemetadata and dsetool stop with "Unable to find java
     * executable" when java is not on its PATH (a JDK under /opt, JAVA_HOME set only in the service's unit or the image).
     */
    internal fun javaEnvironment(): String =
        process?.javaHome?.let { "[ -n \"\$JAVA_HOME\" ] || JAVA_HOME=${shellQuote(it)}; export JAVA_HOME; " } ?: ""

    /** One nodetool call, without the [javaEnvironment], which a script sets once at its start (see [nodetoolScript]). */
    private fun nodetoolCommand(command: String) =
        listOf(shellQuote(nodetool!!), options.nodetoolArgs.trim(), command).filter { it.isNotEmpty() }.joinToString(" ")

    /** A script of nodetool calls, with JAVA_HOME set once ahead of all of them, so that `a || b` keeps its meaning. */
    internal fun nodetoolScript(script: String) = javaEnvironment() + script

    /** nodetool status on this node, for finding the other nodes, without collecting anything. */
    fun nodetoolStatus(): String? {
        collectProcessOnly()
        resolveNodetool()
        return nodetool?.let { shell.capture(nodetoolScript(nodetoolCommand("status")), options.commandTimeoutSeconds) }
    }

    private fun resolveNodetool() {
        nodetool = options.nodetool
            ?: shell.capture("command -v nodetool")?.trim()?.ifBlank { null }
            ?: run {
                val candidates = process?.nodetoolCandidates() ?: emptyList()
                if (candidates.isEmpty()) null
                else shell.capture("for n in ${candidates.joinToString(" ") { shellQuote(it) }}; do if [ -x \"\$n\" ]; then echo \"\$n\"; exit 0; fi; done; exit 1")?.trim()?.ifBlank { null }
            }
    }

    private fun collectNodetool() {
        resolveNodetool()
        if (nodetool == null) {
            record("nodetool/*", false, "nodetool not found, give --nodetool")
            return
        }
        listOf("status", "ring", "tpstats", "info", "describecluster", "gossipinfo", "version").forEach {
            step("nodetool/$it", nodetoolScript(nodetoolCommand(it)), redact = Redactor::commandLines)
        }
        // tablestats from 3.0, cfstats before; the analysis reads the file as cfstats
        step("nodetool/cfstats", nodetoolScript("${nodetoolCommand("tablestats")} || ${nodetoolCommand("cfstats")}"), options.longCommandTimeoutSeconds)
        collectJmxDump()
    }

    /**
     * Every JMX bean as JSON, with `nodetool sjk mxdump` (Cassandra 4.0+). It reaches JMX the way nodetool does, so it needs
     * no JMX port open to the network. When it is not available the analysis falls back to the table statistics.
     *
     * One bean that cannot be sent over JMX stops the whole dump half way (DSE Search: the `WebappLoader` of its Tomcat), so when
     * the dump is not complete JSON the domains that the analysis reads are dumped one by one and put together.
     */
    private fun collectJmxDump() {
        val file = File(nodeDir, "jmx_dump.json")
        val result = shell.run(nodetoolScript(nodetoolCommand("sjk mxdump")), file, options.longCommandTimeoutSeconds)
        val beans = JmxDump.beans(file)
        if (beans != null) {
            file.writeText(JmxDump.document(listOf(beans)))
            record("jmx_dump.json", true, if (result.ok) "" else "exit ${result.exitCode}, the JSON is complete")
            return
        }
        val why = result.stderr.lines().firstOrNull { it.isNotBlank() }?.trim() ?: "no JSON beans"
        val parts = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val part = File(nodeDir, "jmx_dump.part")
        for (domain in JmxDump.analysedDomains) {
            shell.run(nodetoolScript(nodetoolCommand("sjk mxdump -q ${shellQuote(domain)}")), part, options.longCommandTimeoutSeconds)
            JmxDump.beans(part)?.let { parts.add(it) } ?: missing.add(domain)
        }
        part.delete()
        if (parts.isEmpty()) {
            file.delete()
            record("jmx_dump.json", false, "sjk mxdump: $why; the table statistics will be used")
            return
        }
        file.writeText(JmxDump.document(parts))
        record("jmx_dump.json", true, "the full dump failed ($why), dumped ${JmxDump.analysedDomains.size - missing.size} domains one by one" +
            if (missing.isEmpty()) "" else ", missing ${missing.joinToString(", ")}")
    }

    private fun collectOs() {
        step("os/hostname", "hostname")
        step("os/meminfo", "cat /proc/meminfo")
        step("os/sysctl", "sysctl -a 2>/dev/null", keepPartial = true)
        step("os/lscpu", "lscpu")
        step("os/ip_addr", "ip -o addr show")
        step("os/os", "cat /etc/os-release")
        step("os/fstab", "cat /etc/fstab")
        step("os/limits.conf", "cat /etc/security/limits.conf", trySudo = true)
        step("os/limits.d/cassandra.conf", "cat /etc/security/limits.d/cassandra.conf", trySudo = true)
        step("os/transparent_hugepage-defrag", "cat /sys/kernel/mm/transparent_hugepage/defrag")
        step("os/blockdev-report", "blockdev --report", trySudo = true, keepPartial = true)
        // only the time service that is there, so that the analysis does not read an error as a time source
        step("os/chronyc_sources", "command -v chronyc >/dev/null && chronyc sources")
        step("os/ntpq_p", "command -v ntpq >/dev/null && ntpq -p")

        val p = process
        val java = p?.let { it.absolute(it.java) } ?: "java"
        step("os/java-version", "${shellQuote(java)} -version 2>&1")
        // the environment of the Cassandra process, which is what the analysis checks; the shell's own as a fallback
        val environ = if (p != null) "tr '\\0' '\\n' < /proc/${p.pid}/environ" else "env"
        if (!step("os/env", environ, trySudo = true, redact = Redactor::environment) && p != null) {
            step("os/env", "env", redact = Redactor::environment)
        }
    }

    /** The storage directory that exists on the node (the first candidate with a `data` directory), the first candidate otherwise. */
    private val storageDirectory: String by lazy {
        val candidates = process?.storageDirectoryCandidates() ?: listOf("/var/lib/cassandra")
        firstDirectoryWith("data", candidates) ?: candidates.first()
    }

    @Suppress("UNCHECKED_CAST")
    internal fun dataDirectories(): List<String> {
        val fromYaml = (cassandraYaml["data_file_directories"] as? List<Any?>)?.mapNotNull { it?.toString() }
        return fromYaml?.ifEmpty { null } ?: listOf("$storageDirectory/data")
    }

    private fun commitlogDirectory(): String =
        cassandraYaml["commitlog_directory"]?.toString() ?: "$storageDirectory/commitlog"

    /**
     * The kernel name of the block device that holds [path] (for example `dm-0` or `nvme0n1p1`), or null. From the device file
     * that df names, or, when that file is not there (a container has no /dev/mapper), from the mount's major:minor in /sys/dev/block.
     */
    private fun deviceOf(path: String): String? =
        shell.capture("set -- \$(df -P ${shellQuote(path)} | awk 'NR==2{print \$1, \$6}'); " +
            "r=\$(readlink -f \"\$1\" 2>/dev/null); if [ -n \"\$r\" ] && [ -e \"\$r\" ]; then basename \"\$r\"; exit 0; fi; " +
            "mm=\$(mountpoint -d \"\$2\" 2>/dev/null) && [ -e \"/sys/dev/block/\$mm\" ] && basename \"\$(readlink -f /sys/dev/block/\$mm)\"")
            ?.trim()?.ifBlank { null }

    private fun collectStorage() {
        // df with each device resolved to its kernel name, which is how the analysis matches it with lsblk and /sys/block
        step("storage/df-size", "df -P | while read -r fs blocks used avail capacity mount; do case \"\$fs\" in /dev/*) " +
            "r=\$(readlink -f \"\$fs\" 2>/dev/null); if [ -n \"\$r\" ] && [ -e \"\$r\" ]; then fs=\$r; " +
            "else mm=\$(mountpoint -d \"\$mount\" 2>/dev/null) && [ -e \"/sys/dev/block/\$mm\" ] && fs=/dev/\$(basename \"\$(readlink -f /sys/dev/block/\$mm)\"); fi;; esac; " +
            "echo \"\$fs \$blocks \$used \$avail \$capacity \$mount\"; done", keepPartial = true)
        step("os/lsblk_custom.txt", "lsblk -l -n -o KNAME,TYPE,FSTYPE,MOUNTPOINT,ROTA")

        val dataDevices = dataDirectories().mapNotNull { deviceOf(it) }.distinct()
        val commitlogDevice = deviceOf(commitlogDirectory())
        if (dataDevices.isEmpty()) {
            record("os-metrics/disk_device.txt", false, "the devices of the data directories were not found")
            return
        }
        val locations = StringBuilder("data ${dataDevices.joinToString(",")}\n")
        if (commitlogDevice != null) locations.append("commitlog $commitlogDevice\n")
        File(nodeDir, "os-metrics").mkdirs()
        File(nodeDir, "os-metrics/disk_device.txt").writeText(locations.toString())
        record("os-metrics/disk_device.txt", true, "")
        (dataDevices + listOfNotNull(commitlogDevice)).distinct().forEach { device ->
            // a partition has no queue of its own, it uses its disk's
            val queue = "q=/sys/class/block/$device/queue; [ -d \$q ] || q=/sys/class/block/$device/../queue"
            step("storage/read_ahead_kb-$device.txt", "$queue; cat \$q/read_ahead_kb")
            // a device-mapper device (LVM, dm-crypt) has no scheduler: the disk under it (its first slave) schedules its I/O
            val underlying = "if [ ! -f \$q/scheduler ]; then s=\$(ls /sys/class/block/$device/slaves 2>/dev/null | head -1); " +
                "if [ -n \"\$s\" ]; then q=/sys/class/block/\$s/queue; [ -d \$q ] || q=/sys/class/block/\$s/../queue; fi; fi"
            step("storage/scheduler-$device.txt", "$queue; $underlying; cat \$q/scheduler")
        }
    }

    /** The newest system.log files that fit in the size limit; the current one always. */
    internal fun selectLogs(listing: String, limitBytes: Long): List<String> {
        val files = listing.lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            val size = parts.getOrNull(0)?.toLongOrNull()
            if (size == null || parts.size < 2) null else parts[1] to size
        }
        var total = 0L
        val selected = mutableListOf<String>()
        for ((name, size) in files) {
            if (selected.isNotEmpty() && total + size > limitBytes) break
            selected.add(name)
            total += size
        }
        return selected
    }

    private fun collectLogs() {
        val logDir = options.logDir ?: firstDirectoryWith("system.log", process?.logDirectoryCandidates()
            ?: listOf("/var/log/cassandra", "/var/log/dse"))
        if (logDir == null) {
            record("logs/system.log", false, "system.log not found, give --log-dir")
            return
        }
        // newest first, with sizes
        val listScript = "cd ${shellQuote(logDir)} && for f in \$(ls -1t system.log*); do echo \"\$(wc -c < \"\$f\") \$f\"; done"
        val listing = shell.capture(listScript) ?: (if (shell.sudoAllowed) shell.capture(listScript, sudo = true) else null)
        if (listing == null) {
            record("logs/system.log", false, "cannot list $logDir")
            return
        }
        selectLogs(listing, options.maxLogMegabytes * 1024 * 1024).forEach { name ->
            if (copy("logs/$name", "$logDir/$name", timeoutSeconds = options.longCommandTimeoutSeconds)) decompress(File(nodeDir, "logs/$name"))
        }
    }

    /** Rotated logs are compressed by logback (`system.log.1.zip`, `.gz`); the analysis reads plain text. */
    internal fun decompress(file: File) {
        val target = when {
            file.name.endsWith(".zip") -> File(file.parentFile, file.name.removeSuffix(".zip"))
            file.name.endsWith(".gz") -> File(file.parentFile, file.name.removeSuffix(".gz"))
            else -> return
        }
        try {
            if (file.name.endsWith(".zip")) {
                ZipInputStream(file.inputStream()).use { zip ->
                    if (zip.nextEntry != null) target.outputStream().use { zip.copyTo(it) }
                }
            } else {
                GZIPInputStream(file.inputStream()).use { gz -> target.outputStream().use { gz.copyTo(it) } }
            }
            file.delete()
        } catch (e: Exception) {
            record("logs/${file.name}", false, "cannot decompress: ${e.message}")
        }
    }

    /** The first executable of [candidates], after [explicit] and the PATH, or null. */
    private fun findTool(explicit: String?, name: String, candidates: List<String>): String? =
        explicit
            ?: shell.capture("command -v $name")?.trim()?.ifBlank { null }
            ?: candidates.ifEmpty { null }?.let { list ->
                shell.capture("for n in ${list.distinct().joinToString(" ") { shellQuote(it) }}; do if [ -x \"\$n\" ]; then echo \"\$n\"; exit 0; fi; done; exit 1")?.trim()?.ifBlank { null }
            }

    /** `find` of the Statistics.db files of the live sstables: `<data dir>/<keyspace>/<table>-<id>/`, not snapshots, backups or index tables. */
    private fun statisticsFind(): String =
        dataDirectories().joinToString(" ") { shellQuote(it) }.let { dirs ->
            "find $dirs -mindepth 3 -maxdepth 3 -name '*-Statistics.db' -type f 2>/dev/null"
        }

    /**
     * SSTable statistics (row counts, incremental repair) for `sstable-statistics/<keyspace>/<table dir>/`, read on the node by its
     * own sstablemetadata: it reads its own format, which the analysis cannot always (DSE 6 `bti` files, Cassandra 5.0), so no
     * DSE jars are needed here. Partition keys and clustering values are masked. One JVM start per 500 sstables.
     * When the node has no sstablemetadata, the Statistics.db files themselves are copied, as the DataStax collector did: the
     * analysis reads those of Apache Cassandra 3.0 to 4.x; DSE ones need dse-stats-converter.
     */
    internal fun collectSSTableStatistics() {
        val folder = File(nodeDir, "sstable-statistics")
        val tool = findTool(options.sstablemetadata, "sstablemetadata", (process ?: CassandraProcess.NONE).sstablemetadataCandidates())
        if (tool == null) {
            copyStatisticsFiles(folder, "sstablemetadata not found (give --sstablemetadata)")
            return
        }
        val raw = File(folder, "sstablemetadata.out")
        val script = "${javaEnvironment()}${statisticsFind()} -print0 | xargs -0 -r -n 500 ${shellQuote(tool)}"
        var result = shell.run(script, raw, options.longCommandTimeoutSeconds)
        // data directories are often readable only by the Cassandra user
        if (!SSTableMetadataOutput.hasSections(raw) && shell.sudoAllowed) result = shell.run(script, raw, options.longCommandTimeoutSeconds, sudo = true)
        val written = SSTableMetadataOutput.split(raw.takeIf { it.isFile }?.readText() ?: "", folder)
        raw.delete()
        when {
            written > 0 -> record("sstable-statistics/", true, "$written sstables" + if (result.ok) "" else ", partial: exit ${result.exitCode}")
            result.ok -> record("sstable-statistics/", true, "no sstables")
            else -> copyStatisticsFiles(folder, "sstablemetadata failed: ${result.stderr.lines().lastOrNull { it.isNotBlank() } ?: "exit ${result.exitCode}"}")
        }
    }

    /** The Statistics.db files, in one tar stream, into [folder]/<keyspace>/<table dir>/. */
    private fun copyStatisticsFiles(folder: File, why: String) {
        val tar = File(folder, "statistics.tar")
        // strip the data directory so that the archive holds <keyspace>/<table dir>/<file>
        val script = "for d in ${dataDirectories().joinToString(" ") { shellQuote(it) }}; do [ -d \"\$d\" ] && (cd \"\$d\" && find . -mindepth 3 -maxdepth 3 -name '*-Statistics.db' -type f -print0 | tar --null -T - -cf - ); done"
        var result = shell.run(script, tar, options.longCommandTimeoutSeconds)
        if ((!result.ok || tar.length() == 0L) && shell.sudoAllowed) result = shell.run(script, tar, options.longCommandTimeoutSeconds, sudo = true)
        // several data directories give several archives one after the other; -i reads past the end-of-archive blocks
        val extracted = tar.length() > 0 && runProcess(listOf("tar", "-xif", tar.absolutePath, "-C", folder.absolutePath), File(folder, ".tar.out"), options.commandTimeoutSeconds).ok
        tar.delete()
        File(folder, ".tar.out").delete()
        val count = folder.walkTopDown().count { it.name.endsWith("-Statistics.db") }
        if (extracted && count > 0) record("sstable-statistics/", true, "$why; copied $count Statistics.db files (DSE: read with dse-stats-converter)")
        else record("sstable-statistics/", false, "$why; the Statistics.db files could not be copied either")
    }

    /**
     * DSE Search: the solrconfig.xml of each search core, `solr/<keyspace.table>/solrconfig.xml`, with dsetool. The cores are the
     * directories of `solr.data` in the data directories (or `solr_data_dir` of dse.yaml), so cqlsh is not needed to find them.
     */
    private fun collectSearchCores() {
        val dseYaml = File(nodeDir, "conf/dse.yaml")
        if (process?.isDse != true && !dseYaml.isFile) return
        val solrDataDir = if (dseYaml.isFile) Regex("(?m)^solr_data_dir:\\s*(\\S+)").find(dseYaml.readText())?.groupValues?.get(1) else null
        val solrDirs = listOfNotNull(solrDataDir) + dataDirectories().map { "$it/solr.data" } + "$storageDirectory/data/solr.data"
        val listScript = "for d in ${solrDirs.distinct().joinToString(" ") { shellQuote(it) }}; do [ -d \"\$d\" ] && ls -1 \"\$d\"; done; true"
        val cores = (shell.capture(listScript) ?: "").lines().map { it.trim() }.filter { Regex("[^./\\s]+\\.[^./\\s]+").matches(it) }.distinct()
        if (cores.isEmpty()) return
        val dsetool = findTool(options.dsetool, "dsetool", (process ?: CassandraProcess.NONE).dsetoolCandidates())
        if (dsetool == null) {
            record("solr/*", false, "${cores.size} search cores but dsetool not found, give --dsetool")
            return
        }
        cores.forEach { core ->
            val path = "solr/$core/solrconfig.xml"
            val command = javaEnvironment() + listOf(shellQuote(dsetool), options.dsetoolArgs.trim(), "get_core_config", shellQuote(core)).filter { it.isNotEmpty() }.joinToString(" ")
            if (step(path, command, redact = Redactor::commandLines)) {
                val file = File(nodeDir, path)
                val text = file.readText()
                val start = text.indexOf("<?xml").takeIf { it >= 0 } ?: text.indexOf("<config")
                if (start < 0) {
                    file.delete()
                    steps.removeAt(steps.size - 1)
                    record(path, false, "dsetool gave no solrconfig: ${text.lines().firstOrNull { it.isNotBlank() } ?: ""}")
                } else if (start > 0) file.writeText(text.substring(start))
            }
        }
    }

    /** The EC2 availability zone and instance type when the node runs on AWS (IMDSv2, one second timeout). */
    private fun collectCloud() {
        val token = "t=\$(curl -s -f -m 1 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60') && " +
            "curl -s -f -m 1 -H \"X-aws-ec2-metadata-token: \$t\" http://169.254.169.254/latest/meta-data/"
        val available = shell.capture("command -v curl >/dev/null && ${token}instance-type", timeoutSeconds = 10) != null
        if (!available) return
        step("cloud/aws-instance-type.txt", "${token}instance-type")
        step("cloud/aws-az.txt", "${token}placement/availability-zone")
    }

    /** The node's CQL addresses as this machine may reach them: those in cassandra.yaml, then the one we reach it at. */
    fun cqlAddresses(portOverride: Int? = null): List<InetSocketAddress> {
        val port = portOverride ?: cassandraYaml["native_transport_port"]?.toString()?.toIntOrNull() ?: 9042
        val fromYaml = listOf("broadcast_rpc_address", "rpc_address", "native_transport_address")
            .mapNotNull { cassandraYaml[it]?.toString()?.trim() }
            .filter { it.isNotBlank() && it != "0.0.0.0" && it != "::" }
        return (fromYaml + listOfNotNull(shell.address)).distinct()
            .map { InetSocketAddress(it, port) }
            .filter { !it.isUnresolved }
    }

    /**
     * The schema, with `cqlsh -e 'DESCRIBE SCHEMA'` on this node, into [target]. Tries the address that clients use as well as
     * localhost, since Cassandra often listens only on the node's address.
     */
    fun collectSchema(target: File): Boolean {
        val cqlsh = options.cqlsh
            ?: shell.capture("command -v cqlsh")?.trim()?.ifBlank { null }
            ?: process?.cqlshCandidates()?.let { candidates ->
                shell.capture("for n in ${candidates.joinToString(" ") { shellQuote(it) }}; do if [ -x \"\$n\" ]; then echo \"\$n\"; exit 0; fi; done; exit 1")?.trim()?.ifBlank { null }
            }
        if (cqlsh == null) {
            progress("${shell.target}: cqlsh not found, give --cqlsh; the schema was not collected")
            return false
        }
        val addresses = listOf("") +
            listOf("rpc_address", "broadcast_rpc_address", "native_transport_address", "listen_address")
                .mapNotNull { cassandraYaml[it]?.toString() }
                .filter { it.isNotBlank() && it != "0.0.0.0" && it != "localhost" } +
            listOf("\$(hostname -i | awk '{print \$1}')")
        var lastError = ""
        for (address in addresses.distinct()) {
            val result = shell.run(listOf(shellQuote(cqlsh), options.cqlshArgs.trim(), address, "-e 'DESCRIBE SCHEMA'").filter { it.isNotEmpty() }.joinToString(" "), target, options.longCommandTimeoutSeconds)
            if (result.ok && target.length() > 0 && target.readText().contains("CREATE KEYSPACE")) return true
            // the last line of a Python traceback names the error
            lastError = result.stderr.lines().lastOrNull { it.isNotBlank() }?.trim() ?: "exit ${result.exitCode}"
            // the error is the same at every address when cqlsh itself cannot start
            if (lastError.contains("ModuleNotFoundError") || lastError.contains("ImportError") || lastError.contains("No appropriate Python")) break
        }
        target.delete()
        progress("${shell.target}: cqlsh did not work: $lastError")
        return false
    }
}
