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

import java.nio.file.Paths

/**
 * The running Cassandra (or DSE) process of a node, read from `ps -eo pid=,user=,args=`. Its command line says where
 * the installation keeps its configuration, logs and data, whether it was installed from a package or a tarball.
 */
data class CassandraProcess(val pid: Int, val user: String, val java: String, val args: List<String>, val workingDirectory: String? = null) {

    /** [path] made absolute: a tarball started as `bin/cassandra` has paths relative to its working directory. */
    internal fun absolute(path: String): String {
        if (path.startsWith("/") || workingDirectory == null) return normalise(path)
        return normalise("$workingDirectory/$path")
    }

    private fun normalise(path: String) = if (path.startsWith("/")) Paths.get(path).normalize().toString() else path

    /** The JDK (or JRE) that runs the node, for JAVA_HOME: `/opt/java/openjdk` for `/opt/java/openjdk/bin/java`; null when unknown. */
    val javaHome: String? get() = absolute(java).takeIf { it.startsWith("/") && it.endsWith("/bin/java") }?.removeSuffix("/bin/java")

    /** The `-Dname=value` system properties of the JVM. */
    val systemProperties: Map<String, String> by lazy {
        args.filter { it.startsWith("-D") && it.contains("=") }
            .associate { it.substring(2).substringBefore("=") to it.substringAfter("=") }
            .mapValues { (key, value) -> if (key in pathProperties) absolute(value) else value }
    }

    /** The class path entries, in order. */
    val classPath: List<String> by lazy {
        val i = args.indexOfFirst { it == "-cp" || it == "-classpath" || it == "--class-path" }
        if (i < 0 || i + 1 >= args.size) emptyList() else args[i + 1].split(":").filter { it.isNotBlank() }.map { absolute(it) }
    }

    val isDse get() = args.any { it.contains("com.datastax.bdp.DseModule") || it.contains("com.datastax.bdp.server") }

    /** The DSE installation directory (`/opt/dse`, `/usr/share/dse`), from the location of the DSE jars; null for Apache Cassandra. */
    val dseHome: String? by lazy {
        systemProperties["dse.home"]
            ?: classPath.firstOrNull { Regex(".*/lib/dse-core-[^/]*\\.jar").matches(it) }?.substringBefore("/lib/")
    }

    /**
     * The installation directory, from `cassandra.home` or from the location of the Cassandra jars. For DSE, whose
     * Cassandra jar is `resources/cassandra/lib/dse-db-all-*.jar`, the DSE installation directory.
     */
    val home: String? by lazy {
        systemProperties["cassandra.home"]
            ?: classPath.firstOrNull { Regex(".*/lib/(apache-)?cassandra-[^/]*\\.jar").matches(it) }?.substringBefore("/lib/")
            ?: classPath.firstOrNull { it.endsWith("/build/classes/main") }?.substringBefore("/build/")
            ?: dseHome
    }

    /** Directories that may hold dse.yaml, most likely first: a tarball keeps it in `resources/dse/conf`, a package in `/etc/dse`. */
    fun dseConfigDirectoryCandidates(): List<String> =
        classPath.filter { !it.endsWith(".jar") && !it.endsWith("*") } +
            listOfNotNull(dseHome?.let { "$it/resources/dse/conf" }) + listOf("/etc/dse")

    /** Directories that may hold cassandra.yaml, most likely first. */
    fun configDirectoryCandidates(): List<String> {
        val fromConfigProperty = systemProperties["cassandra.config"]
            ?.removePrefix("file://")?.substringBeforeLast("/")?.let { absolute(it) }
        // cassandra.in.sh puts $CASSANDRA_CONF first on the class path
        val fromClassPath = classPath.filter { !it.endsWith(".jar") && !it.endsWith("*") }
        return listOfNotNull(fromConfigProperty) + fromClassPath +
            listOfNotNull(home?.let { "$it/conf" }, home?.let { "$it/resources/cassandra/conf" }) +
            listOf("/etc/cassandra", "/etc/cassandra/conf", "/etc/dse/cassandra")
    }

    /** Directories that may hold system.log, most likely first. */
    fun logDirectoryCandidates(): List<String> =
        listOfNotNull(systemProperties["cassandra.logdir"], home?.let { "$it/logs" }) +
            listOf("/var/log/cassandra", "/var/log/dse")

    /** The directory that holds data, commitlog, hints and saved_caches unless cassandra.yaml says otherwise. */
    fun storageDirectory(): String = systemProperties["cassandra.storagedir"] ?: home?.let { "$it/data" } ?: "/var/lib/cassandra"

    /**
     * Directories that may hold data, commitlog, hints and saved_caches, most likely first. DSE sets `cassandra.storagedir`
     * to a directory that need not exist (`/opt/dse/data` in its image) and keeps its data in `/var/lib/cassandra`.
     */
    fun storageDirectoryCandidates(): List<String> = listOf(storageDirectory(), "/var/lib/cassandra").distinct()

    /** Where nodetool may be, most likely first, after any on the PATH. */
    fun nodetoolCandidates(): List<String> =
        listOfNotNull(home?.let { "$it/bin/nodetool" }, home?.let { "$it/resources/cassandra/bin/nodetool" }) +
            listOf("/usr/bin/nodetool", "/usr/share/dse/bin/nodetool", "/usr/share/cassandra/bin/nodetool")

    /** Where the sstablemetadata tool may be, after any on the PATH: tarball, DSE tarball, packages and the Docker images. */
    fun sstablemetadataCandidates(): List<String> =
        listOfNotNull(home?.let { "$it/tools/bin/sstablemetadata" }, home?.let { "$it/resources/cassandra/tools/bin/sstablemetadata" }) +
            listOf("/usr/bin/sstablemetadata", "/usr/share/cassandra/tools/bin/sstablemetadata", "/opt/cassandra/tools/bin/sstablemetadata",
                "/usr/share/dse/resources/cassandra/tools/bin/sstablemetadata", "/opt/dse/resources/cassandra/tools/bin/sstablemetadata")

    /** Where dsetool may be, after any on the PATH. */
    fun dsetoolCandidates(): List<String> =
        listOfNotNull(dseHome?.let { "$it/bin/dsetool" }) + listOf("/usr/bin/dsetool", "/usr/share/dse/bin/dsetool", "/opt/dse/bin/dsetool")

    fun cqlshCandidates(): List<String> =
        listOfNotNull(home?.let { "$it/bin/cqlsh" }, home?.let { "$it/resources/cassandra/bin/cqlsh" }) +
            listOf("/usr/bin/cqlsh", "/usr/share/dse/bin/cqlsh")

    companion object {
        /** No process: the locations of a default installation. */
        val NONE = CassandraProcess(0, "", "java", emptyList())

        private val pathProperties = setOf("cassandra.home", "cassandra.logdir", "cassandra.storagedir")

        private val markers = listOf("org.apache.cassandra.service.CassandraDaemon", "com.datastax.bdp.DseModule", "com.datastax.bdp.server.DseDaemon")

        /** Finds the Cassandra process in the output of `ps -eo pid=,user=,args=`, or null when none runs. */
        fun parse(psOutput: String): CassandraProcess? {
            val line = psOutput.lines().firstOrNull { l -> markers.any { l.contains(it) } } ?: return null
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 3) return null
            val pid = parts[0].toIntOrNull() ?: return null
            val args = parts.drop(2)
            return CassandraProcess(pid, parts[1], args.first(), args)
        }
    }
}
