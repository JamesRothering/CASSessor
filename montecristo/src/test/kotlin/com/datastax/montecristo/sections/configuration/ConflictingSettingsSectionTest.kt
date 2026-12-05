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
import com.datastax.montecristo.model.application.ConflictingSettings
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

internal class ConflictingSettingsSectionTest {

    private fun cluster(version: DatabaseVersion, vararg yamls: String): Cluster {
        val nodes = yamls.mapIndexed { i, yaml -> ObjectCreators.createNode("node${i + 1}", cassandraYaml = CassandraYamlParser.parse(yaml)) }
        return Cluster(nodes, false, false, version, mockk<Schema>(relaxed = true), mockk<BlockedTasks>(relaxed = true), mockk<IMetricServer>(relaxed = true), mutableListOf<LoadError>())
    }

    private fun document(cluster: Cluster, recs: MutableList<Recommendation>): String =
        ConflictingSettingsSection().getDocument(cluster, mockk<Searcher>(relaxed = true), recs, ExecutionProfile.default())

    @Test
    fun noConflictMeansNoSection() {
        val recs = mutableListOf<Recommendation>()
        val doc = document(cluster(DatabaseVersion.latest50(), "compaction_throughput: 64MiB/s\nread_request_timeout_in_ms: 5000"), recs)
        assertThat(doc).isEqualTo("")
        assertThat(recs).isEmpty()
    }

    @Test
    fun legacyAfterNewIsReportedWithTheLegacyValueInEffect() {
        val recs = mutableListOf<Recommendation>()
        val doc = document(cluster(DatabaseVersion.latest50(), "compaction_throughput: 25MiB/s\ncompaction_throughput_mb_per_sec: 50"), recs)
        assertThat(doc).contains("## Conflicting settings")
        assertThat(doc).contains("`compaction_throughput`")
        assertThat(doc).contains("`compaction_throughput_mb_per_sec` (line 2)")
        assertThat(doc).contains("25MiB/s (line 1)")
        assertThat(doc).contains("`compaction_throughput_mb_per_sec`: 50")
        assertThat(recs.size).isEqualTo(1)
        assertThat(recs[0].priority).isEqualTo(RecommendationPriority.NEAR)
    }

    @Test
    fun newAfterLegacyIsReportedWithTheNewValueInEffect() {
        val recs = mutableListOf<Recommendation>()
        val doc = document(cluster(DatabaseVersion.latest50(), "compaction_throughput_mb_per_sec: 50\ncompaction_throughput: 25MiB/s"), recs)
        assertThat(doc).contains("`compaction_throughput`: 25MiB/s")
        assertThat(recs.size).isEqualTo(1)
    }

    @Test
    fun severalSettingsAndSeveralNodesAreGrouped() {
        val recs = mutableListOf<Recommendation>()
        val both = "compaction_throughput: 25MiB/s\ncompaction_throughput_mb_per_sec: 50\nread_request_timeout: 6s\nread_request_timeout_in_ms: 5000"
        val doc = document(cluster(DatabaseVersion.latest50(), both, both, "cluster_name: fine"), recs)
        assertThat(doc).contains("node1, node2")
        assertThat(doc).doesNotContain("node3")
        assertThat(doc).contains("`read_request_timeout`")
        assertThat(recs.size).isEqualTo(1)
    }

    @Test
    fun versionsBeforeUnitsAreNotChecked() {
        val recs = mutableListOf<Recommendation>()
        val doc = document(cluster(DatabaseVersion.latest311(), "compaction_throughput: 25MiB/s\ncompaction_throughput_mb_per_sec: 50"), recs)
        assertThat(doc).isEqualTo("")
        assertThat(recs).isEmpty()
    }

    @Test
    fun findReportsLineNumbers() {
        val yaml = CassandraYamlParser.parse("cluster_name: x\nmax_hint_window: 3h\nmax_hint_window_in_ms: 10800000")
        val conflicts = ConflictingSettings.find(yaml)
        assertThat(conflicts.size).isEqualTo(1)
        assertThat(conflicts[0].newLine).isEqualTo(2)
        assertThat(conflicts[0].legacyLine).isEqualTo(3)
        assertThat(conflicts[0].effectiveName).isEqualTo("max_hint_window_in_ms")
    }
}
