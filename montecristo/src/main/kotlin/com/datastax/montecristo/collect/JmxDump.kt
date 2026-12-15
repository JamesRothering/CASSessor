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

import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import java.io.File

/** The output of `nodetool sjk mxdump`: `{"beans" : [ ... ]}`, after any banner, with `NaN` values as sjk writes them. */
object JmxDump {

    /** The JMX domains that [com.datastax.montecristo.metrics.MetricsReader] reads (ObjectName patterns for `sjk mxdump -q`). */
    val analysedDomains = listOf("org.apache.cassandra.*:*", "java.lang:*", "java.nio:*")

    private val mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS).build()

    /**
     * The text of the beans array, between its brackets, when [file] holds a complete dump; null when it does not exist, has no
     * beans or stops half way. The text is kept as it is (`NaN` and all), which is what the analysis reads.
     */
    fun beans(file: File): String? {
        if (!file.isFile) return null
        val text = file.readText()
        val start = text.indexOf("{")
        if (start < 0) return null
        val json = text.substring(start).trimEnd()
        val tree = try { mapper.readTree(json) } catch (e: Exception) { return null }
        if (tree?.get("beans")?.isArray != true) return null
        val open = json.indexOf("[", json.indexOf("\"beans\""))
        val close = json.lastIndexOf("]")
        return if (open < 0 || close < open) null else json.substring(open + 1, close).trim()
    }

    /** One dump made of the beans of several. */
    fun document(beanArrays: List<String>): String =
        "{\"beans\" : [ " + beanArrays.filter { it.isNotBlank() }.joinToString(", ") + " ]}\n"
}
