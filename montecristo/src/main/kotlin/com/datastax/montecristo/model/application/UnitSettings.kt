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

import java.math.BigDecimal
import java.math.RoundingMode

/** The three families of unit bearing settings introduced in Cassandra 4.1 (CASSANDRA-15234, CASSANDRA-17379). */
enum class UnitKind {
    /** DurationSpec, normalised to milliseconds. */
    DURATION,

    /** DataStorageSpec, normalised to bytes. */
    DATA_STORAGE,

    /** DataRateSpec, normalised to bytes per second. */
    DATA_RATE
}

/**
 * A cassandra.yaml setting that, from Cassandra 4.1, takes a value with units.
 *
 * @param name the 4.1+ name
 * @param legacyName the name before 4.1, which has the unit in its name, or null when the name did not change
 * (for example `key_cache_save_period`, a plain number of seconds before 4.1 and `4h` from 4.1)
 * @param legacyUnit the unit a bare number has, i.e. the unit that was in the legacy name
 * @param default the 4.1+ default in the same notation as the yaml, empty when it is not a fixed value
 */
data class UnitSetting(val name: String, val legacyName: String?, val kind: UnitKind, val legacyUnit: String, val default: String = "") {
    val hasDistinctLegacyName get() = legacyName != null && legacyName != name
}

/**
 * Every setting of cassandra.yaml in Cassandra 4.1 and 5.0 that takes a unit, with the legacy setting that it replaces.
 * The list follows the properties of `org.apache.cassandra.config.Config` that are of type DurationSpec,
 * DataStorageSpec and DataRateSpec, and the `@Replaces` annotations on them.
 */
object UnitSettings {

    private fun d(name: String, legacy: String?, legacyUnit: String, default: String = "") = UnitSetting(name, legacy, UnitKind.DURATION, legacyUnit, default)
    private fun s(name: String, legacy: String?, legacyUnit: String, default: String = "") = UnitSetting(name, legacy, UnitKind.DATA_STORAGE, legacyUnit, default)
    private fun r(name: String, legacy: String?, legacyUnit: String, default: String = "") = UnitSetting(name, legacy, UnitKind.DATA_RATE, legacyUnit, default)

    val all: List<UnitSetting> = listOf(
        // durations, replaced from a name with the unit in it
        d("permissions_validity", "permissions_validity_in_ms", "ms", "2000ms"),
        d("permissions_update_interval", "permissions_update_interval_in_ms", "ms"),
        d("roles_validity", "roles_validity_in_ms", "ms", "2000ms"),
        d("roles_update_interval", "roles_update_interval_in_ms", "ms"),
        d("credentials_validity", "credentials_validity_in_ms", "ms", "2000ms"),
        d("credentials_update_interval", "credentials_update_interval_in_ms", "ms"),
        d("max_hint_window", "max_hint_window_in_ms", "ms", "3h"),
        d("hints_flush_period", "hints_flush_period_in_ms", "ms", "10s"),
        d("read_request_timeout", "read_request_timeout_in_ms", "ms", "5000ms"),
        d("range_request_timeout", "range_request_timeout_in_ms", "ms", "10000ms"),
        d("write_request_timeout", "write_request_timeout_in_ms", "ms", "2000ms"),
        d("counter_write_request_timeout", "counter_write_request_timeout_in_ms", "ms", "5000ms"),
        d("cas_contention_timeout", "cas_contention_timeout_in_ms", "ms", "1000ms"),
        d("truncate_request_timeout", "truncate_request_timeout_in_ms", "ms", "60000ms"),
        d("request_timeout", "request_timeout_in_ms", "ms", "10000ms"),
        d("slow_query_log_timeout", "slow_query_log_timeout_in_ms", "ms", "500ms"),
        d("internode_tcp_connect_timeout", "internode_tcp_connect_timeout_in_ms", "ms", "2000ms"),
        d("internode_tcp_user_timeout", "internode_tcp_user_timeout_in_ms", "ms", "30000ms"),
        d("internode_streaming_tcp_user_timeout", "internode_streaming_tcp_user_timeout_in_ms", "ms", "300000ms"),
        d("cdc_free_space_check_interval", "cdc_free_space_check_interval_ms", "ms", "250ms"),
        d("commitlog_sync_period", "commitlog_sync_period_in_ms", "ms"),
        d("commitlog_sync_group_window", "commitlog_sync_group_window_in_ms", "ms"),
        d("periodic_commitlog_sync_lag_block", "periodic_commitlog_sync_lag_block_in_ms", "ms"),
        d("gc_log_threshold", "gc_log_threshold_in_ms", "ms", "200ms"),
        d("gc_warn_threshold", "gc_warn_threshold_in_ms", "ms", "1000ms"),
        d("native_transport_idle_timeout", "native_transport_idle_timeout_in_ms", "ms", "0ms"),
        d("dynamic_snitch_update_interval", "dynamic_snitch_update_interval_in_ms", "ms", "100ms"),
        d("dynamic_snitch_reset_interval", "dynamic_snitch_reset_interval_in_ms", "ms", "600000ms"),
        d("stream_transfer_task_timeout", null, "ms", "12h"),
        d("streaming_keep_alive_period", "streaming_keep_alive_period_in_secs", "s", "300s"),
        d("cache_load_timeout", "cache_load_timeout_seconds", "s", "30s"),
        d("validation_preview_purge_head_start", "validation_preview_purge_head_start_in_sec", "s", "3600s"),
        d("index_summary_resize_interval", "index_summary_resize_interval_in_minutes", "min", "60m"),
        d("denylist_refresh", "denylist_refresh_seconds", "s", "600s"),
        d("denylist_initial_load_retry", "denylist_initial_load_retry_seconds", "s", "5s"),
        // durations whose name did not change, a bare number is a number of seconds
        d("key_cache_save_period", null, "s", "4h"),
        d("row_cache_save_period", null, "s", "0s"),
        d("counter_cache_save_period", null, "s", "7200s"),
        // durations new in 4.1 and 5.0
        d("streaming_state_expires", null, "s", "3d"),
        d("native_transport_timeout", null, "ms", "12s"),
        d("repair_state_expires", null, "s", "3d"),
        d("trace_type_query_ttl", null, "s", "1d"),
        d("trace_type_repair_ttl", null, "s", "7d"),
        d("streaming_slow_events_log_timeout", null, "s", "10s"),
        d("repair_request_timeout", null, "ms", "120s"),

        // data storage
        s("column_index_size", "column_index_size_in_kb", "KiB", "64KiB"),
        s("column_index_cache_size", "column_index_cache_size_in_kb", "KiB", "2KiB"),
        s("batch_size_warn_threshold", "batch_size_warn_threshold_in_kb", "KiB", "5KiB"),
        s("batch_size_fail_threshold", "batch_size_fail_threshold_in_kb", "KiB", "50KiB"),
        s("compaction_large_partition_warning_threshold", "compaction_large_partition_warning_threshold_mb", "MiB", "100MiB"),
        s("commitlog_segment_size", "commitlog_segment_size_in_mb", "MiB", "32MiB"),
        s("commitlog_total_space", "commitlog_total_space_in_mb", "MiB"),
        s("cdc_total_space", "cdc_total_space_in_mb", "MiB"),
        s("max_value_size", "max_value_size_in_mb", "MiB", "256MiB"),
        s("max_mutation_size", "max_mutation_size_in_kb", "KiB"),
        s("native_transport_max_frame_size", "native_transport_max_frame_size_in_mb", "MiB", "16MiB"),
        s("native_transport_max_request_data_in_flight", "native_transport_max_concurrent_requests_in_bytes", "B"),
        s("native_transport_max_request_data_in_flight_per_ip", "native_transport_max_concurrent_requests_in_bytes_per_ip", "B"),
        s("native_transport_receive_queue_capacity", "native_transport_receive_queue_capacity_in_bytes", "B", "1MiB"),
        s("internode_max_message_size", "internode_max_message_size_in_bytes", "B"),
        s("internode_socket_send_buffer_size", "internode_socket_send_buffer_size_in_bytes", "B"),
        s("internode_socket_receive_buffer_size", "internode_socket_receive_buffer_size_in_bytes", "B"),
        s("internode_application_send_queue_capacity", "internode_application_send_queue_capacity_in_bytes", "B", "4MiB"),
        s("internode_application_send_queue_reserve_endpoint_capacity", "internode_application_send_queue_reserve_endpoint_capacity_in_bytes", "B", "128MiB"),
        s("internode_application_send_queue_reserve_global_capacity", "internode_application_send_queue_reserve_global_capacity_in_bytes", "B", "512MiB"),
        s("internode_application_receive_queue_capacity", "internode_application_receive_queue_capacity_in_bytes", "B", "4MiB"),
        s("internode_application_receive_queue_reserve_endpoint_capacity", "internode_application_receive_queue_reserve_endpoint_capacity_in_bytes", "B", "128MiB"),
        s("internode_application_receive_queue_reserve_global_capacity", "internode_application_receive_queue_reserve_global_capacity_in_bytes", "B", "512MiB"),
        s("memtable_heap_space", "memtable_heap_space_in_mb", "MiB"),
        s("memtable_offheap_space", "memtable_offheap_space_in_mb", "MiB"),
        s("key_cache_size", "key_cache_size_in_mb", "MiB"),
        s("row_cache_size", "row_cache_size_in_mb", "MiB", "0MiB"),
        s("counter_cache_size", "counter_cache_size_in_mb", "MiB"),
        s("file_cache_size", "file_cache_size_in_mb", "MiB"),
        s("networking_cache_size", "networking_cache_size_in_mb", "MiB"),
        s("index_summary_capacity", "index_summary_capacity_in_mb", "MiB"),
        s("repair_session_space", "repair_session_space_in_mb", "MiB"),
        s("hinted_handoff_throttle", "hinted_handoff_throttle_in_kb", "KiB", "1024KiB"),
        s("batchlog_replay_throttle", "batchlog_replay_throttle_in_kb", "KiB", "1024KiB"),
        s("trickle_fsync_interval", "trickle_fsync_interval_in_kb", "KiB", "10240KiB"),
        s("sstable_preemptive_open_interval", "sstable_preemptive_open_interval_in_mb", "MiB", "50MiB"),
        s("max_hints_file_size", "max_hints_file_size_in_mb", "MiB", "128MiB"),
        s("max_hints_size_per_host", null, "MiB", "0MiB"),
        s("min_free_space_per_drive", "min_free_space_per_drive_in_mb", "MiB", "50MiB"),
        // data storage new in 4.1 and 5.0
        s("coordinator_read_size_warn_threshold", null, "B"),
        s("coordinator_read_size_fail_threshold", null, "B"),
        s("local_read_size_warn_threshold", null, "B"),
        s("local_read_size_fail_threshold", null, "B"),
        s("row_index_read_size_warn_threshold", null, "B"),
        s("row_index_read_size_fail_threshold", null, "B"),
        s("min_tracked_partition_size", null, "B", "1MiB"),
        s("guardrails.partition_size_warn_threshold", null, "B"),
        s("guardrails.partition_size_fail_threshold", null, "B"),
        s("guardrails.column_value_size_warn_threshold", null, "B"),
        s("guardrails.column_value_size_fail_threshold", null, "B"),
        s("guardrails.collection_size_warn_threshold", null, "B"),
        s("guardrails.collection_size_fail_threshold", null, "B"),
        s("guardrails.data_disk_usage_max_disk_size", null, "B"),
        s("sai_string_term_size_warn_threshold", null, "B", "1KiB"),
        s("sai_string_term_size_fail_threshold", null, "B", "8KiB"),
        s("sai_frozen_term_size_warn_threshold", null, "B", "8KiB"),
        s("sai_frozen_term_size_fail_threshold", null, "B", "8KiB"),
        s("sai_vector_term_size_warn_threshold", null, "B", "16KiB"),
        s("sai_vector_term_size_fail_threshold", null, "B", "32KiB"),

        // data rates
        r("compaction_throughput", "compaction_throughput_mb_per_sec", "MiB/s", "64MiB/s"),
        r("stream_throughput_outbound", "stream_throughput_outbound_megabits_per_sec", "Mb/s", "24MiB/s"),
        r("inter_dc_stream_throughput_outbound", "inter_dc_stream_throughput_outbound_megabits_per_sec", "Mb/s", "24MiB/s"),
        r("entire_sstable_stream_throughput_outbound", null, "MiB/s", "24MiB/s"),
        r("entire_sstable_inter_dc_stream_throughput_outbound", null, "MiB/s", "24MiB/s")
    )

    private val byName: Map<String, UnitSetting> = all.associateBy { it.name }
    private val byLegacyName: Map<String, UnitSetting> = all.filter { it.hasDistinctLegacyName }.associateBy { it.legacyName!! }

    fun find(name: String): UnitSetting? = byName[name] ?: byLegacyName[name]
}

/** Converts the textual values of unit bearing settings to a single unit per [UnitKind]. */
object UnitParser {

    private val valueAndUnit = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s*([^\\d\\s].*?)?\\s*$")

    // multipliers to milliseconds, as a decimal because of the units below a millisecond
    private val durationUnits = mapOf(
        "ns" to BigDecimal("0.000001"), "us" to BigDecimal("0.001"), "µs" to BigDecimal("0.001"),
        "ms" to BigDecimal.ONE, "s" to BigDecimal(1000), "m" to BigDecimal(60_000), "min" to BigDecimal(60_000),
        "h" to BigDecimal(3_600_000), "d" to BigDecimal(86_400_000)
    )

    // multipliers to bytes. The 1000 based units are not valid in Cassandra, they are accepted so that a
    // value which Cassandra would reject is still reported as it was written
    private val storageUnits = mapOf(
        "B" to 1L, "KiB" to 1024L, "MiB" to 1024L * 1024, "GiB" to 1024L * 1024 * 1024, "TiB" to 1024L * 1024 * 1024 * 1024,
        "KB" to 1000L, "MB" to 1_000_000L, "GB" to 1_000_000_000L, "TB" to 1_000_000_000_000L
    )

    /** Returns the value in milliseconds, bytes or bytes per second, null when the text is not a number with a known unit. */
    fun parse(text: String, kind: UnitKind, bareNumberUnit: String): Long? {
        val match = valueAndUnit.find(text) ?: return null
        val number = BigDecimal(match.groupValues[1])
        val unit = match.groupValues[2].ifEmpty { bareNumberUnit }
        return when (kind) {
            UnitKind.DURATION -> durationUnits[unit]?.let { number.multiply(it).setScale(0, RoundingMode.DOWN).toLong() }
            UnitKind.DATA_STORAGE -> storageUnits[unit]?.let { number.multiply(BigDecimal(it)).setScale(0, RoundingMode.DOWN).toLong() }
            UnitKind.DATA_RATE -> parseRate(number, unit)
        }
    }

    private fun parseRate(number: BigDecimal, unit: String): Long? {
        if (!unit.endsWith("/s")) {
            return null
        }
        val quantity = unit.removeSuffix("/s")
        // bits are written with a lower case b, as in the legacy stream_throughput_outbound_megabits_per_sec
        return if (quantity.endsWith("b") && quantity != "B") {
            val bitsPerUnit = mapOf("b" to 1L, "Kb" to 1000L, "Mb" to 1_000_000L, "Gb" to 1_000_000_000L)[quantity] ?: return null
            number.multiply(BigDecimal(bitsPerUnit)).divide(BigDecimal(8)).setScale(0, RoundingMode.DOWN).toLong()
        } else {
            val bytes = storageUnits[quantity] ?: return null
            number.multiply(BigDecimal(bytes)).setScale(0, RoundingMode.DOWN).toLong()
        }
    }
}
