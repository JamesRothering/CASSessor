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

package com.datastax.montecristo.helpers

import org.slf4j.LoggerFactory
import java.net.URL
import java.util.Properties

/**
 * The few things Montecristo fetches from the internet (the latest release of each version, the stock cassandra.yaml
 * of a version) and what it falls back on when it cannot: the copies bundled in the jar under /offline.
 *
 * Offline mode is on when `--offline` is passed to `discovery`, the system property `montecristo.offline` is
 * `true`, or the environment variable `MONTECRISTO_OFFLINE` is `true`. In offline mode the network is not touched at all.
 * When not in offline mode but a fetch fails, the bundled copy is used too, with a warning.
 * The bundled copies are the latest releases as of when the project was last updated, so a report generated offline may
 * judge a cluster against a release that is no longer the latest.
 */
object Network {

    const val OFFLINE_PROPERTY = "montecristo.offline"
    const val OFFLINE_ENVIRONMENT_VARIABLE = "MONTECRISTO_OFFLINE"
    private const val TIMEOUT_MS = 10_000

    private val logger = LoggerFactory.getLogger(this::class.java)

    @Volatile
    private var forcedOffline = false

    val isOffline: Boolean
        get() = forcedOffline
            || System.getProperty(OFFLINE_PROPERTY)?.toBoolean() == true
            || System.getenv(OFFLINE_ENVIRONMENT_VARIABLE)?.toBoolean() == true

    fun goOffline() {
        forcedOffline = true
    }

    /** The text at the url, or null when in offline mode or when it cannot be fetched. */
    fun fetchText(url: String): String? {
        if (isOffline) {
            logger.info("Offline mode, not fetching $url")
            return null
        }
        return try {
            val connection = URL(url).openConnection()
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.getInputStream().bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            logger.warn("Could not fetch $url (${e.javaClass.simpleName}: ${e.message}), using the copy bundled with Montecristo instead")
            null
        }
    }

    /** The text of a file bundled in the jar under /offline, null if there is none. */
    fun bundledText(name: String): String? {
        return this::class.java.getResource("/offline/$name")?.readText()
    }

    /** The latest release of a version (for example "5.0" or "dse.6.8") that was known when this was built. */
    fun bundledLatestRelease(version: String): String? {
        val properties = Properties()
        this::class.java.getResourceAsStream("/offline/latest-versions.properties")?.use { properties.load(it) }
        return properties.getProperty(version)
    }
}
