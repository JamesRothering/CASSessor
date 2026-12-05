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

import com.datastax.montecristo.model.Cluster

/**
 * A cassandra.yaml that sets a unit based setting twice, once with its legacy name (`compaction_throughput_mb_per_sec`)
 * and once with its 4.1+ name (`compaction_throughput`). Cassandra accepts both and the one that comes last in the
 * file wins (CASSANDRA-17379), which an administrator may not be aware of.
 */
data class SettingConflict(
    val setting: UnitSetting,
    val newValue: String,
    val newLine: Int?,
    val legacyValue: String,
    val legacyLine: Int?
) {
    /** The name of the setting that Cassandra will use. Without line numbers it cannot be known, the 4.1+ name is assumed. */
    val effectiveName: String get() = if (legacyInEffect()) setting.legacyName!! else setting.name
    val effectiveValue: String get() = if (legacyInEffect()) legacyValue else newValue

    private fun legacyInEffect() = newLine != null && legacyLine != null && legacyLine > newLine
}

object ConflictingSettings {

    /** The unit settings that are present under both of their names. Only meaningful for a Cassandra which accepts the units (4.1+). */
    fun find(yaml: CassandraYaml): List<SettingConflict> {
        return UnitSettings.all.filter { it.hasDistinctLegacyName }.mapNotNull { setting ->
            val newValue = yaml.get(setting.name, "not_set")
            val legacyValue = yaml.get(setting.legacyName!!, "not_set")
            if (newValue != "not_set" && legacyValue != "not_set") {
                SettingConflict(setting, newValue, yaml.lineFor(setting.name), legacyValue, yaml.lineFor(setting.legacyName))
            } else {
                null
            }
        }
    }

    /** The conflicts of every node of the cluster, by host name. Nothing for a database version that does not take the new names. */
    fun find(cluster: Cluster): Map<String, List<SettingConflict>> {
        if (!cluster.databaseVersion.hasUnitYamlValues() || cluster.isDse) {
            return emptyMap()
        }
        return cluster.nodes.associate { Pair(it.hostname, find(it.cassandraYaml)) }.filterValues { it.isNotEmpty() }
    }
}
