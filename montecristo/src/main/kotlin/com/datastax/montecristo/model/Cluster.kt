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

package com.datastax.montecristo.model

import com.datastax.montecristo.helpers.ByteCountHelper
import com.datastax.montecristo.helpers.Utils
import com.datastax.montecristo.metrics.IMetricServer
import com.datastax.montecristo.model.application.ConfigValue
import com.datastax.montecristo.model.application.UnitKind
import com.datastax.montecristo.model.application.UnitParser
import com.datastax.montecristo.model.application.UnitSettings
import com.datastax.montecristo.model.application.ConfigurationSetting
import com.datastax.montecristo.model.metrics.BlockedTasks
import com.datastax.montecristo.model.schema.Schema
import com.datastax.montecristo.model.versions.DatabaseVersion
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

data class Cluster(val nodes: List<Node>,
                   val isAws: Boolean,
                   val isDse: Boolean,
                   val databaseVersion: DatabaseVersion,
                   val schema: Schema,
                   val blockedTasks: BlockedTasks, // TODO - this shouldn't be a top level object, feels like it should be attached to the nodes or metrics
                   val metricServer: IMetricServer,
                   val loadErrors: MutableList<LoadError>) {

    private data class SelectedConfigValue(val configSetting: String, val value: String, val isLegacy: Boolean, val defaultValue: String, val defaultUnits: String)

    // config helpers
    fun getSetting(configSetting: String, configSource: ConfigSource, default: String = "", isList: Boolean = false): ConfigurationSetting {
        val values = // If config setting is commented, it'll get the default value
            nodes.associate { node ->
                // If config setting is commented, it'll get the default value
                val yaml = if (configSource == ConfigSource.CASS) node.cassandraYaml else node.dseYaml
                val foundValue = yaml.get(configSetting, "not_set", isList)
                if (foundValue == "not_set") {
                    Pair(node.hostname, ConfigValue( false, default,"","", configSetting))
                } else {
                    Pair(node.hostname, ConfigValue (true, default, foundValue, "", configSetting,))
                }
            }

            return ConfigurationSetting(name = configSetting, values = values)
    }

    fun getSetting(configSource: ConfigSource,
                   configSetting: String,
                   defaultValue: String = "",
                   defaultUnits: String="",
                   legacyConfigSetting: String,
                   legacyDefaultValue: String = "",
                   legacyDefaultUnits: String="",
                   isList: Boolean = false): ConfigurationSetting {
        val values = // If config setting is commented, it'll get the default value
            nodes.associate { node ->
                val yaml = if (configSource == ConfigSource.CASS) node.cassandraYaml else node.dseYaml
                val currentValue = yaml.get(configSetting, "not_set", isList)
                val legacyValue = yaml.get(legacyConfigSetting, "not_set", isList)
                val currentConfigValue = SelectedConfigValue(configSetting, currentValue, isLegacy = false, defaultValue, defaultUnits)
                val legacyConfigValue = SelectedConfigValue(legacyConfigSetting, legacyValue, isLegacy = true, legacyDefaultValue, legacyDefaultUnits)

                val supportsUnits = this.databaseVersion.hasUnitYamlValues()
                val selectedConfig = selectSettingValue(yaml, currentConfigValue, legacyConfigValue, supportsUnits)
                if (selectedConfig == null) {
                    // not set, so report the default that applies to this version, using the same normalised form as a set value
                    val (defaultToUse, defaultUnitsToUse) = if (supportsUnits) Pair(defaultValue, defaultUnits) else Pair(legacyDefaultValue, legacyDefaultUnits)
                    val normalisedDefault = if (defaultUnitsToUse.isNotEmpty() && defaultToUse.isNotEmpty()) {
                        ByteCountHelper.parseByteCountWithRate("$defaultToUse $defaultUnitsToUse").bytes.toString()
                    } else {
                        defaultToUse
                    }
                    val shownDefault = if (supportsUnits && defaultUnits.isNotEmpty()) "$defaultValue$defaultUnits" else defaultToUse
                    Pair(node.hostname, ConfigValue(false, normalisedDefault, "", defaultUnitsToUse, if (supportsUnits) configSetting else legacyConfigSetting).also { it.display = shownDefault })
                } else if (legacyDefaultUnits.isNotEmpty()) {
                    val valueToParse = if (selectedConfig.isLegacy) {
                        // Add units to legacy values so they can be parsed like modern unit-bearing values.
                        "${selectedConfig.value} $legacyDefaultUnits"
                    } else {
                        selectedConfig.value
                    }
                    val parsed = parseSetting(selectedConfig.configSetting, valueToParse, node.hostname, legacyDefaultValue, legacyDefaultUnits)
                    parsed.second.display = selectedConfig.value
                    parsed
                } else {
                    Pair(node.hostname, ConfigValue( true, legacyDefaultValue, selectedConfig.value, legacyDefaultUnits, selectedConfig.configSetting))
                }
            }
        // could be a mix of config names used here, but in the report we are only going to mention the first one.
        return ConfigurationSetting(name = values.firstNotNullOf{c -> c.value.configSetting}, values = values)
    }

    /**
     * Reads a setting that takes units from Cassandra 4.1 (see [UnitSettings]), whichever of its two forms is in the yaml.
     * Use either the 4.1+ name or the legacy name. Where both are present the one on the later line wins, as in Cassandra
     * (CASSANDRA-17379). The value is normalised to milliseconds, bytes or bytes per second, depending on the kind
     * of setting, so that it can be compared and used in calculations without regard to how it was written. The value as
     * it was written is kept for display, see [ConfigValue.getDisplayValue].
     *
     * @param default what to report when the setting is not set, in the normalised unit. Defaults to the Cassandra 4.1+ default.
     * @param defaultDisplay how to display that default, which is `default` unless given.
     */
    fun getUnitSetting(configSetting: String, configSource: ConfigSource = ConfigSource.CASS, default: String? = null, defaultDisplay: String? = null): ConfigurationSetting {
        val definition = UnitSettings.find(configSetting) ?: throw IllegalArgumentException("$configSetting is not a setting that takes units")
        val supportsUnits = this.databaseVersion.hasUnitYamlValues()
        val unitName = when (definition.kind) {
            UnitKind.DURATION -> "ms"
            UnitKind.DATA_STORAGE -> "B"
            UnitKind.DATA_RATE -> "B/s"
        }
        val shownDefault = defaultDisplay ?: default ?: definition.default
        val defaultNormalised = default ?: UnitParser.parse(definition.default, definition.kind, definition.legacyUnit)?.toString() ?: ""

        val nameUsed = mutableMapOf<String, String>()
        val values = nodes.associate { node ->
            val yaml = if (configSource == ConfigSource.CASS) node.cassandraYaml else node.dseYaml
            val current = SelectedConfigValue(definition.name, yaml.get(definition.name, "not_set"), isLegacy = false, "", "")
            val legacy = if (definition.hasDistinctLegacyName) {
                SelectedConfigValue(definition.legacyName!!, yaml.get(definition.legacyName, "not_set"), isLegacy = true, "", "")
            } else {
                SelectedConfigValue(definition.name, "not_set", isLegacy = true, "", "")
            }
            val selected = if (definition.hasDistinctLegacyName) {
                selectSettingValue(yaml, current, legacy, supportsUnits)
            } else {
                current.takeIf { it.value != "not_set" }
            }
            val reportedName = if (supportsUnits || !definition.hasDistinctLegacyName) definition.name else definition.legacyName!!
            // the ConfigValue is the same whichever name the node used, so that nodes that spell the same quantity differently are consistent
            if (selected == null) {
                nameUsed[node.hostname] = reportedName
                Pair(node.hostname, ConfigValue(false, defaultNormalised, "", unitName, definition.name).also { it.display = shownDefault })
            } else {
                nameUsed[node.hostname] = selected.configSetting
                val normalised = UnitParser.parse(selected.value, definition.kind, definition.legacyUnit)?.toString() ?: selected.value
                Pair(node.hostname, ConfigValue(true, defaultNormalised, normalised, unitName, definition.name).also { it.display = selected.value })
            }
        }
        // the name of the setting is the one used by the first node, as in getSetting
        return ConfigurationSetting(name = nameUsed[nodes.first().hostname] ?: definition.name, values = values)
    }

    private fun selectSettingValue(
        yaml: com.datastax.montecristo.model.application.YamlConfig,
        currentConfigValue: SelectedConfigValue,
        legacyConfigValue: SelectedConfigValue,
        supportsUnitValues : Boolean
    ): SelectedConfigValue? {
        val hasCurrent = currentConfigValue.value != "not_set"
        val hasLegacy = legacyConfigValue.value != "not_set"

        return when {
            !hasCurrent && !hasLegacy -> null
            !supportsUnitValues -> if (hasLegacy) legacyConfigValue else null
            hasCurrent && !hasLegacy -> currentConfigValue
            !hasCurrent && hasLegacy -> legacyConfigValue
            else -> {
                val currentLineNumber = yaml.lineFor(currentConfigValue.configSetting)
                val legacyLineNumber = yaml.lineFor(legacyConfigValue.configSetting)
                if (currentLineNumber == null || legacyLineNumber == null || currentLineNumber >= legacyLineNumber) {
                    currentConfigValue
                } else {
                    legacyConfigValue
                }
            }
        }
    }

    private fun parseSetting(
        configSetting: String,
        valueFound: String,
        hostName: String,
        defaultValue: String,
        defaultUnits: String,
    ): Pair<String, ConfigValue> {
        // are we expecting this setting to have units? (and does the DB even support them? ignore if it doesn't
        if (defaultUnits != "") {
            val parsedConfig = ByteCountHelper.parseByteCountWithRate(valueFound)
            return Pair(hostName, ConfigValue( true, defaultValue, parsedConfig.bytes.toString(), parsedConfig.unit, configSetting))
        } else {
            return Pair(hostName, ConfigValue( true, defaultValue, valueFound, defaultUnits, configSetting))
        }
    }

    fun getNode(nodeName : String) : Node? {
        return nodes.firstOrNull { it.hostname == nodeName }
    }

    fun isMultiDC() : Boolean {
        // is there just a single DC name?
        return getDCNames().size > 1
    }

    fun getDCNames() : List<String> {
        return nodes.map { it.info.dataCenter }.toSet().toList()
    }

    fun getNodesFromDC(dc : String) : List<Node> {
        return nodes.filter { it.info.dataCenter == dc }
    }

    fun getLogDurationsInHours(limitInDays : Long): Map<String, Double> {

        val logDurations = this.metricServer.getLogDurations() // map of node to min / max
        val mapOfDurations: Map<String, Double> = logDurations.mapValues {
            val minDate = Utils.tryParseDate (it.value.first )
            val maxDate = Utils.tryParseDate (it.value.second )
            val duration = minDate.until(maxDate, ChronoUnit.MINUTES) / 60.0
            minOf(duration, (limitInDays.toDouble() * 24.0))
        }
        return mapOfDurations
    }

    fun getLogMinDatesToUse(daysToInclude : Long) : Map<String, LocalDateTime> {
        val logDurations = this.metricServer.getLogDurations() // map of node to min / max
        val mapOfLogMinDates = logDurations.map {
            val minDate = Utils.tryParseDate (it.value.first )
            val maxDate = Utils.tryParseDate (it.value.second )

            val maxDateMinusXDays = maxDate.minusDays(daysToInclude)
            val minDateToUse = if (minDate.isAfter(maxDateMinusXDays)) { minDate } else { maxDateMinusXDays }

            Pair(it.key,  minDateToUse)
        }.toMap()
        return mapOfLogMinDates
    }

    fun isLogEntryParsingTruncated(daysToInclude : Long) : Map<String, Boolean> {
        val logDurations = this.metricServer.getLogDurations() // map of node to min / max
        val mapOfNodesTruncated = logDurations.map {
            val minDate = Utils.tryParseDate (it.value.first )
            val maxDate = Utils.tryParseDate (it.value.second )
            val maxDateMinus90Days = maxDate.minusDays(daysToInclude)
            Pair(it.key,  !minDate.isAfter(maxDateMinus90Days))
        }.toMap()
        return mapOfNodesTruncated
    }
}