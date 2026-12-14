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

package com.datastax.montecristo.fileLoaders.parsers.schema

import com.datastax.montecristo.collect.DriverSchema
import com.datastax.montecristo.metrics.SqlLiteMetricServer
import com.datastax.montecristo.model.schema.Schema
import com.datastax.montecristo.model.versions.DatabaseVersion
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/**
 * `collect` reads the schema with cqlsh, or with the Java driver when cqlsh does not work on the nodes. Both files here come
 * from the same Cassandra 4.1.12 node: the analysis must read the same schema from either.
 */
internal class DriverSchemaParseTest {

    private val metricsDb = mockk<SqlLiteMetricServer>(relaxed = true)

    private fun read(name: String) = javaClass.getResourceAsStream("/fileLoaders/parsers/schema/$name")!!.reader().readText()

    private fun parse(name: String, cql: String = read(name)): Schema = SchemaParser.parse(
        cql,
        metricsDb, DatabaseVersion.fromString("4.1.12"), true
    )

    /** What the report uses from each table, in a form that compares as text. */
    private fun summary(schema: Schema): List<String> =
        schema.keyspaces.map { "keyspace ${it.name} ${it.strategy} ${it.options}" }.sorted() +
            schema.tables.map { t ->
                listOf(
                    "table ${t.name}", "pk ${t.partitionKeys}", "ck ${t.clusteringColumns}",
                    "fields ${t.fields.mapValues { it.value.toString() }.toSortedMap()}",
                    "compaction ${t.compactionStrategy}", "gc ${t.gcGrace}", "rr ${t.readRepair}/${t.dcLocalReadRepair}",
                    "compression ${t.compression}", "caching ${t.caching}", "fp ${t.fpChance}",
                    "mv ${t.isMV} 2i ${t.is2i} sai ${t.isSai} sasi ${t.isSasi} index ${t.indexName} base ${t.baseTableName}",
                    "nonFrozen ${t.hasNonFrozenCollections()}/${t.hasNonFrozenTypes()}"
                ).joinToString(" | ")
            }.sorted() +
            schema.types.map { "type $it" }.sorted()

    @Test
    fun driverAndCqlshSchemasGiveTheSameModel() {
        val cqlsh = summary(parse("cassandra-4.1-cqlsh.cql"))
        // the fixture is the driver's raw text: the collector shortens the replication class as it writes the file
        val driver = summary(parse("cassandra-4.1-java-driver.cql", DriverSchema.asCqlsh(read("cassandra-4.1-java-driver.cql"))))
            // the one difference kept: the driver names a user type with its keyspace, which no check reads differently
            .map { it.replace("frozen<shop.address>", "frozen<address>") }
        assertThat(cqlsh).hasSize(6)
        assertThat(driver).containsExactlyElementsOf(cqlsh)
    }

    @Test
    fun replicationClassIsShortened() {
        assertThat(DriverSchema.asCqlsh("CREATE KEYSPACE a WITH replication = { 'class' : 'org.apache.cassandra.locator.NetworkTopologyStrategy', 'dc1': '3' }"))
            .isEqualTo("CREATE KEYSPACE a WITH replication = { 'class': 'NetworkTopologyStrategy', 'dc1': '3' }")
        // a custom strategy outside Cassandra keeps its name
        assertThat(DriverSchema.asCqlsh("{ 'class' : 'com.example.MyStrategy' }")).isEqualTo("{ 'class' : 'com.example.MyStrategy' }")
    }
}
