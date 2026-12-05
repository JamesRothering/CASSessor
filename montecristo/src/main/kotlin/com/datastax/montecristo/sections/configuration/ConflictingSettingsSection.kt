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

import com.datastax.montecristo.logs.Searcher
import com.datastax.montecristo.model.Cluster
import com.datastax.montecristo.model.application.ConflictingSettings
import com.datastax.montecristo.model.application.SettingConflict
import com.datastax.montecristo.model.profiles.ExecutionProfile
import com.datastax.montecristo.sections.DocumentSection
import com.datastax.montecristo.sections.structure.Recommendation
import com.datastax.montecristo.sections.structure.RecommendationType
import com.datastax.montecristo.sections.structure.near
import com.datastax.montecristo.utils.MarkdownTable

/**
 * Warns when a cassandra.yaml has a unit based setting under both its legacy and its 4.1+ name.
 * The section is left out of the report when no node has such a conflict.
 */
class ConflictingSettingsSection : DocumentSection {
    override fun getDocument(
        cluster: Cluster,
        logSearcher: Searcher,
        recs: MutableList<Recommendation>,
        executionProfile: ExecutionProfile
    ): String {
        val conflicts = ConflictingSettings.find(cluster)
        if (conflicts.isEmpty()) {
            return ""
        }

        // identical conflicts on several nodes are one row
        val grouped = conflicts.flatMap { (hostname, list) -> list.map { Pair(hostname, it) } }
            .groupBy({ it.second }, { it.first })
            .toSortedMap(compareBy<SettingConflict>({ it.setting.name }, { it.newValue }, { it.legacyValue }))

        val table = MarkdownTable("Setting", "Legacy name", "Legacy value", "New value", "In effect", "Nodes")
        grouped.forEach { (conflict, nodes) ->
            table.addRow()
                .addField("`${conflict.setting.name}`")
                .addField("`${conflict.setting.legacyName}`" + (conflict.legacyLine?.let { " (line $it)" } ?: ""))
                .addField(conflict.legacyValue)
                .addField(conflict.newValue + (conflict.newLine?.let { " (line $it)" } ?: ""))
                .addField("`${conflict.effectiveName}`: ${conflict.effectiveValue}")
                .addField(nodes.sorted().joinToString(", "))
        }

        val args = super.createDocArgs(cluster)
        args["conflicts"] = table.toString()
        recs.near(
            RecommendationType.CONFIGURATION,
            "The cassandra.yaml of ${conflicts.size} node${if (conflicts.size > 1) "s" else ""} sets a setting twice, with the legacy name and with the new name. " +
                "Cassandra uses the one that is last in the file, which may not be the value that was intended. We recommend removing the legacy setting, so that only one of the two is present in cassandra.yaml."
        )
        return compileAndExecute("configuration/configuration_conflicting_settings.md", args)
    }
}
