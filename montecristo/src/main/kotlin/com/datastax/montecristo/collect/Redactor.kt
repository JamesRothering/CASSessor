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
 * Removes secrets from collected files before they are written, so that a collection can leave the production network.
 * Secrets are replaced with `****`, which the yaml parsers read as text (upstream issue #9).
 */
object Redactor {
    const val MASK = "****"

    // yaml keys that end in a secret word: keystore_password, truststore_password, password, search_password, key_passphrase,
    // client_secret. Not num_tokens, initial_token or credentials_validity, which are settings and not secrets
    private val yamlSecret = Regex("^(\\s*-?\\s*(?:[A-Za-z0-9._]*_)?(?:password|passphrase|secret|secret_key)\\s*:\\s*)(\\S.*)$", RegexOption.IGNORE_CASE)

    // command line arguments: nodetool -pw x, --password x, -Dsomething.password=x
    private val argSecret = Regex("((?:^|\\s)(?:-pw|-p|--password|--pass)\\s+)(\\S+)")
    private val propertySecret = Regex("(-D[A-Za-z0-9_.]*(?:password|passphrase|secret)[A-Za-z0-9_.]*=)(\\S+)", RegexOption.IGNORE_CASE)

    // environment variables
    private val envSecret = Regex("^([A-Za-z0-9_]*(PASS|SECRET|TOKEN|CREDENTIAL|PRIVATE_KEY|ACCESS_KEY)[A-Za-z0-9_]*=)(.*)$", RegexOption.IGNORE_CASE)

    fun yaml(text: String): String = text.lines().joinToString("\n") { line ->
        val m = yamlSecret.find(line)
        if (m == null || line.trimStart().startsWith("#")) line else m.groupValues[1] + MASK
    }

    fun commandLines(text: String): String = text.lines().joinToString("\n") { line ->
        propertySecret.replace(argSecret.replace(line) { it.groupValues[1] + MASK }) { it.groupValues[1] + MASK }
    }

    fun environment(text: String): String = text.lines().joinToString("\n") { line ->
        val m = envSecret.find(line)
        if (m == null) line else m.groupValues[1] + MASK
    }

    // sstablemetadata prints partition keys with the first and last tokens, `First token: 1151423 (customer-alice)`
    // (`(key=...)` in some versions), and clustering values; the analysis needs neither
    private val tokenWithKey = Regex("^(\\s*(?:First|Last) token:\\s*\\S+\\s*)\\(.*\\)\\s*$")
    private val keyOrClusteringLine = Regex(
        "^(\\s*(?:covered clusterings|minClusteringValues|maxClusteringValues|minClustringValues|maxClustringValues|First key|Last key|Partition key|Min key|Max key)\\s*:).*$",
        RegexOption.IGNORE_CASE
    )

    /** Masks the partition keys and clustering values in sstablemetadata output, which are data, not metadata. */
    fun sstableMetadata(text: String): String = text.lines().joinToString("\n") { line ->
        val token = tokenWithKey.find(line)
        val key = keyOrClusteringLine.find(line)
        when {
            token != null -> token.groupValues[1] + "($MASK)"
            key != null -> key.groupValues[1] + " " + MASK
            else -> line
        }
    }

    fun redactFile(file: File, redact: (String) -> String) {
        if (file.isFile) file.writeText(redact(file.readText()))
    }
}
