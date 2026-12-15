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

import java.io.File

/**
 * The output of `sstablemetadata` for many sstables at once, split into one `<keyspace>/<table dir>/<sstable>-Statistics.txt`
 * per sstable: the files that [com.datastax.montecristo.fileLoaders.parsers.statistics.SSTableStatisticsParser] reads.
 * Every sstable's part starts with `SSTable: <data dir>/<keyspace>/<table>-<id>/<sstable>` (Cassandra 3.0 to 5.0, DSE 5.1 to 6.9).
 */
object SSTableMetadataOutput {

    private val header = Regex("^SSTable: (\\S+)\\s*$")

    // the tool's own log lines (WARN about the IO queue depth on DSE), which are not part of any sstable's metadata
    private val logLine = Regex("^(TRACE|DEBUG|INFO|WARN|ERROR)\\s+(\\[[^]]*]\\s+)?\\d{2}:\\d{2}:\\d{2}.*")

    fun hasSections(file: File): Boolean = file.isFile && file.useLines { lines -> lines.any { header.matches(it) } }

    /** `<keyspace>/<table dir>/<sstable>-Statistics.txt` for the path of a `SSTable:` line, or null when it has no keyspace and table. */
    internal fun relativePath(sstablePath: String): String? {
        val parts = sstablePath.trimEnd('/').split("/").filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val name = parts.last().removeSuffix("-Data.db").removeSuffix("-Statistics.db")
        return "${parts[parts.size - 3]}/${parts[parts.size - 2]}/$name-Statistics.txt"
    }

    /** Splits [output] into files under [folder], with keys and clustering values masked; returns how many were written. */
    fun split(output: String, folder: File): Int {
        var written = 0
        var current: String? = null
        val body = StringBuilder()
        fun flush() {
            val path = current ?: return
            val file = File(folder, path)
            file.parentFile.mkdirs()
            file.writeText(Redactor.sstableMetadata(body.toString()))
            written++
        }
        for (line in output.lines()) {
            val m = header.matchEntire(line)
            if (m != null) {
                flush()
                current = relativePath(m.groupValues[1])
                body.setLength(0)
                body.append(line).append('\n')
            } else if (current != null && !logLine.matches(line)) {
                body.append(line).append('\n')
            }
        }
        flush()
        return written
    }
}
