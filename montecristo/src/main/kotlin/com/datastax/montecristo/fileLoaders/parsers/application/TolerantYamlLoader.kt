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

package com.datastax.montecristo.fileLoaders.parsers.application

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import org.slf4j.LoggerFactory

/**
 * Loads the yaml files collected from a node (cassandra.yaml, dse.yaml) without letting a single bad line
 * take the whole analysis down.
 *
 * Collected files may have had their secrets redacted with a run of asterisks, for example
 * `keystore_password: ****`, which is not valid yaml (a `*` starts an alias). Those values are quoted so that
 * they load as the literal string. Any other line the yaml parser rejects is blanked out (the line count is kept,
 * so reported line numbers are still the ones in the original file) and loading is retried.
 */
object TolerantYamlLoader {

    private val logger = LoggerFactory.getLogger(this::class.java)

    private const val MAX_BLANKED_LINES = 25

    // `key: ****`, `- key: ****` or `key: **** # comment`
    private val redactedValue = Regex("^(\\s*(?:-\\s+)?[^#\\s][^#]*?:[ \\t]+)(\\*+)([ \\t]*(?:#.*)?)$", RegexOption.MULTILINE)

    fun quoteRedactedValues(data: String): String {
        return redactedValue.replace(data) { "${it.groupValues[1]}\"${it.groupValues[2]}\"${it.groupValues[3]}" }
    }

    /** Returns the yaml as a json tree together with the text that was actually parsed. */
    fun load(data: String): Pair<JsonNode, String> {
        var text = quoteRedactedValues(data)
        val yamlReader = ObjectMapper(YAMLFactory())
        val jsonWriter = ObjectMapper()
        var blanked = 0
        while (true) {
            try {
                val obj = yamlReader.readValue(text, Any::class.java)
                return Pair(jsonWriter.readTree(jsonWriter.writeValueAsString(obj)), text)
            } catch (e: JsonProcessingException) {
                val lineNumber = e.location?.lineNr ?: -1
                val lines = text.split("\n").toMutableList()
                if (blanked >= MAX_BLANKED_LINES || lineNumber < 1 || lineNumber > lines.size || lines[lineNumber - 1].isBlank()) {
                    throw e
                }
                logger.warn("Ignoring line $lineNumber of the yaml file, it could not be parsed: ${lines[lineNumber - 1].trim()}")
                lines[lineNumber - 1] = ""
                text = lines.joinToString("\n")
                blanked++
            }
        }
    }
}
