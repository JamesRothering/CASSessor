/*
 * Copyright DataStax, Inc.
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

package com.datastax.montecristo.sections.configuration

import com.datastax.montecristo.fileLoaders.parsers.application.CassandraYamlParser
import com.datastax.montecristo.logs.Searcher
import com.datastax.montecristo.metrics.IMetricServer
import com.datastax.montecristo.model.Cluster
import com.datastax.montecristo.model.LoadError
import com.datastax.montecristo.model.metrics.BlockedTasks
import com.datastax.montecristo.model.profiles.ExecutionProfile
import com.datastax.montecristo.model.schema.Schema
import com.datastax.montecristo.model.versions.DatabaseVersion
import com.datastax.montecristo.sections.structure.Recommendation
import com.datastax.montecristo.sections.structure.RecommendationPriority
import com.datastax.montecristo.testHelpers.ObjectCreators
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

internal class CompactionSettingsTest {

    @Test
    fun getDocumentNoRecsValues() {
        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput_mb_per_sec: 128
            concurrent_compactors: 16
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest311(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(0)
        assertThat(template).contains("concurrent_compactors: 16")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 128")
    }

    @Test
    fun getDocumentLowThroughputPerCompactorValues() {
        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput_mb_per_sec: 100
            concurrent_compactors: 16
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest311(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.IMMEDIATE)
        assertThat(recs[0].longForm).isEqualTo("We recommend giving at least 8 MiB/s of throughput to each compactor in order to avoid heap pressure due to excessive throttling.")
        assertThat(template).contains("concurrent_compactors: 16")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 100")
    }

    @Test
    fun getDocumentDefaultCompactionsMb() {
        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput_mb_per_sec: 16
            concurrent_compactors: 2
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest311(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
        assertThat(recs[0].longForm).isEqualTo("We recommend increasing the value of compaction throughput to 64MiB/s, unless Cassandra is running on a single spinning disk. The default compaction throttling to 16MiB/s is usually too low for write-heavy workloads and modern hardware can handle higher values.")
        assertThat(template).contains("concurrent_compactors: 2")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 16")
    }

    @Test
    fun getDocumentUnthrottledCompactionsMb() {
        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput_mb_per_sec: 0
            concurrent_compactors: 2
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest311(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
        assertThat(recs[0].longForm).isEqualTo("The compaction is currently un-throttled. We recommend decreasing this value to 64MiB/s for clusters using SSD storage and 16MiB/s for clusters using spinning disks.")
        assertThat(template).contains("concurrent_compactors: 2")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 0")
    }

    @Test
    fun getDocumentVeryHighCompactionsMb() {

        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput_mb_per_sec: 400
            concurrent_compactors: 2
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest311(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
        assertThat(recs[0].longForm).isEqualTo("The compaction throughput has been set to 400.0 MiB/s, which is unusually high. We recommend reviewing the reason that the setting was altered to be this high.")
        assertThat(template).contains("concurrent_compactors: 2")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 400")
    }


    @Test
    fun getDocumentVeryHighCompactionsMbNewYamlSetting() {

        val cassandraYaml = CassandraYamlParser.parse(
            """
            compaction_throughput: 400MiB/s
            concurrent_compactors: 2
 
            """.trimIndent()
        )
        val node1 = ObjectCreators.createNode("node1",cassandraYaml = cassandraYaml)
        val nodelist = listOf(node1)
        val schema = mockk<Schema>(relaxed = true)
        val blockedTasks = mockk<BlockedTasks>(relaxed = true)
        val metricServer = mockk<IMetricServer>(relaxed = true)
        val searcher = mockk<Searcher>(relaxed = true)
        val cluster = Cluster(nodelist, false, false, DatabaseVersion.latest50(), schema, blockedTasks, metricServer, mutableListOf<LoadError>())
        val compactor = CompactionSettings()
        val recs: MutableList<Recommendation> = mutableListOf()

        val template = compactor.getDocument(cluster, searcher, recs, ExecutionProfile.default())
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
        assertThat(recs[0].longForm).isEqualTo("The compaction throughput has been set to 400.0 MiB/s, which is unusually high. We recommend reviewing the reason that the setting was altered to be this high.")
        assertThat(template).contains("concurrent_compactors: 2")
        assertThat(template).contains("compaction_throughput: 400")
    }

    private fun documentFor(yaml: String, version: DatabaseVersion, recs: MutableList<Recommendation>): String {
        val node1 = ObjectCreators.createNode("node1", cassandraYaml = CassandraYamlParser.parse(yaml))
        val cluster = Cluster(listOf(node1), false, false, version, mockk<Schema>(relaxed = true), mockk<BlockedTasks>(relaxed = true), mockk<IMetricServer>(relaxed = true), mutableListOf<LoadError>())
        return CompactionSettings().getDocument(cluster, mockk<Searcher>(relaxed = true), recs, ExecutionProfile.default())
    }

    @Test
    fun getDocumentUnsetThroughputUsesVersionDefaultLegacy() {
        val recs: MutableList<Recommendation> = mutableListOf()
        val template = documentFor("concurrent_compactors: 2", DatabaseVersion.latest311(), recs)
        // the 3.11 default is 16 MiB/s: it is not "too low per compactor" (8 MiB/s each), it is the known low default
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
        assertThat(recs[0].longForm).startsWith("We recommend increasing the value of compaction throughput to 64MiB/s")
        assertThat(template).contains("compaction_throughput_mb_per_sec: 16")
    }

    @Test
    fun getDocumentUnsetThroughputUsesVersionDefaultUnits() {
        val recs: MutableList<Recommendation> = mutableListOf()
        val template = documentFor("concurrent_compactors: 2", DatabaseVersion.latest50(), recs)
        // the 5.0 default is 64MiB/s, which raises no recommendation
        assertThat(recs.size).isEqualTo(0)
        assertThat(template).contains("compaction_throughput: 64MiB/s")
    }

    @Test
    fun getDocumentLowThroughputPerCompactorMessageIsHumanReadable() {
        val recs: MutableList<Recommendation> = mutableListOf()
        val template = documentFor("compaction_throughput_mb_per_sec: 100\nconcurrent_compactors: 16", DatabaseVersion.latest311(), recs)
        assertThat(template).contains("The throughput per compactor is too low : 6.25 MiB/s")
    }

    @Test
    fun getDocumentShowsTheValueAsWrittenNotAsBytes() {
        val recs: MutableList<Recommendation> = mutableListOf()
        val template = documentFor("compaction_throughput_mb_per_sec: 128\nconcurrent_compactors: 16", DatabaseVersion.latest311(), recs)
        assertThat(template).contains("compaction_throughput_mb_per_sec: 128 \n")
        assertThat(template).doesNotContain("128000000")
    }

    @Test
    fun getDocumentLegacyThroughputIsReadAsMebibytes() {
        // Cassandra reads compaction_throughput_mb_per_sec as MiB/s: 16 is the same as 16MiB/s, the known low default
        val legacy: MutableList<Recommendation> = mutableListOf()
        documentFor("compaction_throughput_mb_per_sec: 16\nconcurrent_compactors: 2", DatabaseVersion.latest50(), legacy)
        val units: MutableList<Recommendation> = mutableListOf()
        documentFor("compaction_throughput: 16MiB/s\nconcurrent_compactors: 2", DatabaseVersion.latest50(), units)
        assertThat(legacy.map { it.longForm }).isEqualTo(units.map { it.longForm })
        assertThat(legacy.single().longForm).startsWith("We recommend increasing the value of compaction throughput to 64MiB/s")
    }

    @Test
    fun getDocumentTwoHundredMebibytesIsNotUnusuallyHigh() {
        // the limit is 200 MiB/s; read as decimal megabytes, 200MiB/s was 209.7 MB/s and above it
        val recs: MutableList<Recommendation> = mutableListOf()
        documentFor("compaction_throughput: 200MiB/s\nconcurrent_compactors: 2", DatabaseVersion.latest50(), recs)
        assertThat(recs).isEmpty()
    }
}
