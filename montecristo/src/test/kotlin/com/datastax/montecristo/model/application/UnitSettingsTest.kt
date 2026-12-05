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

package com.datastax.montecristo.model.application

import com.datastax.montecristo.fileLoaders.parsers.application.CassandraYamlParser
import com.datastax.montecristo.metrics.IMetricServer
import com.datastax.montecristo.model.Cluster
import com.datastax.montecristo.model.ConfigSource
import com.datastax.montecristo.model.LoadError
import com.datastax.montecristo.model.metrics.BlockedTasks
import com.datastax.montecristo.model.schema.Schema
import com.datastax.montecristo.model.versions.DatabaseVersion
import com.datastax.montecristo.testHelpers.ObjectCreators
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

internal class UnitSettingsTest {

    private fun cluster(yaml: String, version: DatabaseVersion): Cluster {
        val node = ObjectCreators.createNode("node1", cassandraYaml = CassandraYamlParser.parse(yaml))
        return Cluster(listOf(node), false, false, version, mockk<Schema>(relaxed = true), mockk<BlockedTasks>(relaxed = true), mockk<IMetricServer>(relaxed = true), mutableListOf<LoadError>())
    }

    private fun value(setting: ConfigurationSetting) = setting.values.values.first()

    @Test
    fun parseDurations() {
        assertThat(UnitParser.parse("5000ms", UnitKind.DURATION, "ms")).isEqualTo(5000L)
        assertThat(UnitParser.parse("5s", UnitKind.DURATION, "ms")).isEqualTo(5000L)
        assertThat(UnitParser.parse("3h", UnitKind.DURATION, "ms")).isEqualTo(10_800_000L)
        assertThat(UnitParser.parse("1d", UnitKind.DURATION, "ms")).isEqualTo(86_400_000L)
        assertThat(UnitParser.parse("2m", UnitKind.DURATION, "ms")).isEqualTo(120_000L)
        assertThat(UnitParser.parse("1500us", UnitKind.DURATION, "ms")).isEqualTo(1L)
        assertThat(UnitParser.parse("2500000ns", UnitKind.DURATION, "ms")).isEqualTo(2L)
        assertThat(UnitParser.parse("2000", UnitKind.DURATION, "ms")).isEqualTo(2000L)
        assertThat(UnitParser.parse("14400", UnitKind.DURATION, "s")).isEqualTo(14_400_000L)
        assertThat(UnitParser.parse("60", UnitKind.DURATION, "min")).isEqualTo(3_600_000L)
        assertThat(UnitParser.parse("10 fortnights", UnitKind.DURATION, "ms")).isNull()
        assertThat(UnitParser.parse("soon", UnitKind.DURATION, "ms")).isNull()
    }

    @Test
    fun parseDataStorage() {
        assertThat(UnitParser.parse("64KiB", UnitKind.DATA_STORAGE, "KiB")).isEqualTo(65_536L)
        assertThat(UnitParser.parse("64", UnitKind.DATA_STORAGE, "KiB")).isEqualTo(65_536L)
        assertThat(UnitParser.parse("32MiB", UnitKind.DATA_STORAGE, "MiB")).isEqualTo(33_554_432L)
        assertThat(UnitParser.parse("2GiB", UnitKind.DATA_STORAGE, "MiB")).isEqualTo(2_147_483_648L)
        assertThat(UnitParser.parse("100", UnitKind.DATA_STORAGE, "B")).isEqualTo(100L)
        assertThat(UnitParser.parse("1.5KiB", UnitKind.DATA_STORAGE, "B")).isEqualTo(1536L)
        assertThat(UnitParser.parse("5 parsecs", UnitKind.DATA_STORAGE, "B")).isNull()
    }

    @Test
    fun parseDataRates() {
        assertThat(UnitParser.parse("64MiB/s", UnitKind.DATA_RATE, "MiB/s")).isEqualTo(67_108_864L)
        assertThat(UnitParser.parse("64", UnitKind.DATA_RATE, "MiB/s")).isEqualTo(67_108_864L)
        assertThat(UnitParser.parse("512KiB/s", UnitKind.DATA_RATE, "MiB/s")).isEqualTo(524_288L)
        assertThat(UnitParser.parse("100B/s", UnitKind.DATA_RATE, "MiB/s")).isEqualTo(100L)
        // the legacy stream throughput was in megabits per second
        assertThat(UnitParser.parse("200", UnitKind.DATA_RATE, "Mb/s")).isEqualTo(25_000_000L)
        assertThat(UnitParser.parse("64MiB", UnitKind.DATA_RATE, "MiB/s")).isNull()
    }

    @Test
    fun theRegistryIsConsistent() {
        val names = UnitSettings.all.map { it.name }
        assertThat(names.toSet().size).isEqualTo(names.size)
        val legacyNames = UnitSettings.all.mapNotNull { it.legacyName }
        assertThat(legacyNames.toSet().size).isEqualTo(legacyNames.size)
        assertThat(legacyNames.intersect(names.toSet())).isEmpty()
        UnitSettings.all.forEach {
            // a default, when there is one, has to be understood by the parser
            if (it.default.isNotEmpty()) {
                assertThat(UnitParser.parse(it.default, it.kind, it.legacyUnit)).describedAs("default of ${it.name}").isNotNull()
            }
            // a bare number has to be understood
            assertThat(UnitParser.parse("1", it.kind, it.legacyUnit)).describedAs("bare number for ${it.name}").isNotNull()
        }
    }

    @Test
    fun theRegistryCoversTheSettingsOfCassandra41And50() {
        listOf(
            "compaction_throughput", "stream_throughput_outbound", "inter_dc_stream_throughput_outbound",
            "entire_sstable_stream_throughput_outbound", "read_request_timeout", "write_request_timeout",
            "range_request_timeout", "request_timeout", "cas_contention_timeout", "truncate_request_timeout",
            "counter_write_request_timeout", "slow_query_log_timeout", "max_hint_window", "hints_flush_period",
            "permissions_validity", "roles_validity", "credentials_validity", "commitlog_sync_period",
            "commitlog_segment_size", "commitlog_total_space", "max_value_size", "column_index_size",
            "batch_size_warn_threshold", "batch_size_fail_threshold", "memtable_heap_space", "memtable_offheap_space",
            "key_cache_size", "counter_cache_size", "key_cache_save_period", "native_transport_max_frame_size",
            "internode_max_message_size", "trickle_fsync_interval", "guardrails.partition_size_warn_threshold"
        ).forEach { assertThat(UnitSettings.find(it)).describedAs(it).isNotNull() }
        assertThat(UnitSettings.find("read_request_timeout_in_ms")!!.name).isEqualTo("read_request_timeout")
        assertThat(UnitSettings.find("no_such_setting")).isNull()
    }

    @Test
    fun newNameWithUnitsIsNormalised() {
        val setting = cluster("read_request_timeout: 7s", DatabaseVersion.latest50()).getUnitSetting("read_request_timeout")
        assertThat(setting.name).isEqualTo("read_request_timeout")
        assertThat(value(setting).isSet).isTrue()
        assertThat(setting.getSingleValue()).isEqualTo("7000")
        assertThat(setting.getSingleDisplayValue()).isEqualTo("7s")
    }

    @Test
    fun legacyNameIsNormalised() {
        val setting = cluster("read_request_timeout_in_ms: 7000", DatabaseVersion.latest50()).getUnitSetting("read_request_timeout")
        assertThat(setting.name).isEqualTo("read_request_timeout_in_ms")
        assertThat(setting.getSingleValue()).isEqualTo("7000")
        assertThat(setting.getSingleDisplayValue()).isEqualTo("7000")
    }

    @Test
    fun legacyMegabitsAreConvertedToBytesPerSecond() {
        val setting = cluster("stream_throughput_outbound_megabits_per_sec: 400", DatabaseVersion.latest50()).getUnitSetting("stream_throughput_outbound")
        assertThat(setting.getSingleValue()).isEqualTo("50000000")
    }

    @Test
    fun whenBothArePresentTheLaterOneWins() {
        val newLast = cluster("commitlog_segment_size_in_mb: 64\ncommitlog_segment_size: 128MiB", DatabaseVersion.latest50()).getUnitSetting("commitlog_segment_size")
        assertThat(newLast.getSingleValue()).isEqualTo((128L * 1024 * 1024).toString())
        val legacyLast = cluster("commitlog_segment_size: 128MiB\ncommitlog_segment_size_in_mb: 64", DatabaseVersion.latest50()).getUnitSetting("commitlog_segment_size")
        assertThat(legacyLast.getSingleValue()).isEqualTo((64L * 1024 * 1024).toString())
    }

    @Test
    fun beforeUnitsOnlyTheLegacyNameCounts() {
        val setting = cluster("commitlog_segment_size: 128MiB\ncommitlog_segment_size_in_mb: 64", DatabaseVersion.latest311()).getUnitSetting("commitlog_segment_size")
        assertThat(setting.name).isEqualTo("commitlog_segment_size_in_mb")
        assertThat(setting.getSingleValue()).isEqualTo((64L * 1024 * 1024).toString())
        val unset = cluster("commitlog_segment_size: 128MiB", DatabaseVersion.latest311()).getUnitSetting("commitlog_segment_size")
        assertThat(value(unset).isSet).isFalse()
    }

    @Test
    fun unsetReportsTheDefault() {
        val setting = cluster("cluster_name: x", DatabaseVersion.latest50()).getUnitSetting("compaction_throughput")
        assertThat(value(setting).isSet).isFalse()
        assertThat(setting.getSingleValue()).isEqualTo("67108864")
        assertThat(setting.getSingleDisplayValue()).isEqualTo("64MiB/s")
        val explicit = cluster("cluster_name: x", DatabaseVersion.latest50()).getUnitSetting("compaction_throughput", ConfigSource.CASS, "0", "not set")
        assertThat(explicit.getSingleValue()).isEqualTo("0")
        assertThat(explicit.getSingleDisplayValue()).isEqualTo("not set")
    }

    @Test
    fun settingWhoseNameDidNotChangeAcceptsBothNumbersAndUnits() {
        assertThat(cluster("key_cache_save_period: 14400", DatabaseVersion.latest311()).getUnitSetting("key_cache_save_period").getSingleValue()).isEqualTo("14400000")
        assertThat(cluster("key_cache_save_period: 4h", DatabaseVersion.latest50()).getUnitSetting("key_cache_save_period").getSingleValue()).isEqualTo("14400000")
    }

    @Test
    fun nestedGuardrailSetting() {
        val setting = cluster("guardrails:\n  partition_size_warn_threshold: 100MiB", DatabaseVersion.latest50()).getUnitSetting("guardrails.partition_size_warn_threshold")
        assertThat(setting.getSingleValue()).isEqualTo((100L * 1024 * 1024).toString())
    }

    @Test
    fun unparsableValueIsKeptAsWritten() {
        val setting = cluster("read_request_timeout: soon", DatabaseVersion.latest50()).getUnitSetting("read_request_timeout")
        assertThat(setting.getSingleValue()).isEqualTo("soon")
    }

    @Test
    fun nodesWritingTheSameQuantityDifferentlyAreConsistent() {
        val nodes = listOf(
            ObjectCreators.createNode("node1", cassandraYaml = CassandraYamlParser.parse("read_request_timeout: 5s")),
            ObjectCreators.createNode("node2", cassandraYaml = CassandraYamlParser.parse("read_request_timeout_in_ms: 5000"))
        )
        val cluster = Cluster(nodes, false, false, DatabaseVersion.latest50(), mockk<Schema>(relaxed = true), mockk<BlockedTasks>(relaxed = true), mockk<IMetricServer>(relaxed = true), mutableListOf<LoadError>())
        assertThat(cluster.getUnitSetting("read_request_timeout").isConsistent()).isTrue()
    }
}
