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

import com.datastax.oss.driver.api.core.CqlSession
import com.datastax.oss.driver.api.core.config.DefaultDriverOption
import com.datastax.oss.driver.api.core.config.DriverConfigLoader
import com.datastax.oss.driver.api.core.metadata.schema.KeyspaceMetadata
import java.io.File
import java.net.InetSocketAddress
import java.time.Duration
import javax.net.ssl.SSLContext

/** How to reach the cluster over CQL from the machine that collects, for [DriverSchema]. */
data class CqlOptions(
    val user: String? = null,
    val passwordFile: String? = null,
    /** TLS with the JVM's default trust store (set it with -Djavax.net.ssl.trustStore in JAVA_OPTS). */
    val ssl: Boolean = false,
    /** Overrides native_transport_port from cassandra.yaml. */
    val port: Int? = null,
    val timeoutSeconds: Long = 30
)

/**
 * The schema read with the Java driver from the machine that collects, for when cqlsh on the nodes does not work: the cqlsh
 * bundled with Cassandra 4.1 and earlier fails on Python 3.12+, and some nodes have no cqlsh or no Python at all.
 * The output has the statements that `DESCRIBE SCHEMA` gives, without the system keyspaces.
 */
object DriverSchema {

    /** Keyspaces that `DESCRIBE SCHEMA` leaves out. */
    internal val systemKeyspaces = setOf(
        "system", "system_schema", "system_auth", "system_distributed", "system_traces", "system_views", "system_virtual_schema",
        // DSE
        "dse_system", "dse_system_local", "dse_security", "dse_leases", "dse_perf", "dse_insights", "dse_insights_local",
        "dse_analytics", "solr_admin", "OpsCenter", "dsefs", "HiveMetaStore", "cfs", "cfs_archive", "spark_system"
    )

    /** The keyspaces' CQL, in name order, as cqlsh would print it. */
    internal fun describe(keyspaces: Collection<KeyspaceMetadata>): String =
        keyspaces.filter { it.name.asInternal() !in systemKeyspaces && !it.isVirtual }
            .sortedBy { it.name.asInternal() }
            .joinToString("\n\n") { asCqlsh(it.describeWithChildren(true).trim()) } + "\n"

    private val replicationClass = Regex("""'class'\s*:\s*'org\.apache\.cassandra\.locator\.(\w+)'""")

    /**
     * The driver names the replication strategy by its full class (`org.apache.cassandra.locator.SimpleStrategy`), where
     * cqlsh gives the short name that the report compares with.
     */
    internal fun asCqlsh(cql: String): String = replicationClass.replace(cql) { "'class': '${it.groupValues[1]}'" }

    /**
     * Writes the schema into [target], trying [addresses] until one answers. Returns null on success, or why it failed.
     */
    fun collect(addresses: List<InetSocketAddress>, options: CqlOptions, target: File): String? {
        if (addresses.isEmpty()) return "no address to connect to"
        val config = DriverConfigLoader.programmaticBuilder()
            // the data centre is taken from the contact points, which we cannot know in advance
            .withString(DefaultDriverOption.LOAD_BALANCING_POLICY_CLASS, "DcInferringLoadBalancingPolicy")
            .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(options.timeoutSeconds))
            .withDuration(DefaultDriverOption.CONNECTION_CONNECT_TIMEOUT, Duration.ofSeconds(options.timeoutSeconds))
            .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(options.timeoutSeconds))
            .withDuration(DefaultDriverOption.METADATA_SCHEMA_REQUEST_TIMEOUT, Duration.ofSeconds(options.timeoutSeconds))
            .withBoolean(DefaultDriverOption.METADATA_TOKEN_MAP_ENABLED, false)
            .withBoolean(DefaultDriverOption.RECONNECT_ON_INIT, false)
            .build()
        var lastError = ""
        // one address at a time: the driver gives up on the whole set at the first unresolved name otherwise
        for (address in addresses.distinct()) {
            try {
                val builder = CqlSession.builder().withConfigLoader(config).addContactPoint(address)
                if (options.user != null) {
                    val password = options.passwordFile?.let { File(it).readText().trim() } ?: ""
                    builder.withAuthCredentials(options.user, password)
                }
                if (options.ssl) builder.withSslContext(SSLContext.getDefault())
                builder.build().use { session ->
                    val schema = describe(session.metadata.keyspaces.values)
                    target.writeText(schema)
                    return null
                }
            } catch (e: Exception) {
                lastError = "$address: ${e.message?.lines()?.firstOrNull() ?: e.javaClass.simpleName}"
            }
        }
        return lastError
    }
}
