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

import com.datastax.montecristo.fileLoaders.parsers.application.CassandraYamlParser
import com.datastax.montecristo.model.versions.DatabaseVersion
import com.datastax.montecristo.sections.configuration.CustomSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

internal class NetworkTest {

    @Before
    fun goOffline() {
        System.setProperty(Network.OFFLINE_PROPERTY, "true")
    }

    @After
    fun backOnline() {
        System.clearProperty(Network.OFFLINE_PROPERTY)
    }

    @Test
    fun offlinePropertyIsHonoured() {
        assertThat(Network.isOffline).isTrue()
        System.setProperty(Network.OFFLINE_PROPERTY, "false")
        assertThat(Network.isOffline).isFalse()
    }

    @Test
    fun offlineNeverTouchesTheNetwork() {
        // an address that cannot resolve: if it were fetched this would be an exception or a long wait
        assertThat(Network.fetchText("http://montecristo-offline-test.invalid/")).isNull()
    }

    @Test
    fun anUnreachableHostFallsBackWhenNotOffline() {
        System.setProperty(Network.OFFLINE_PROPERTY, "false")
        assertThat(Network.fetchText("http://montecristo-offline-test.invalid/")).isNull()
    }

    @Test
    fun latestOssReleasesComeFromTheBundledListWhenOffline() {
        listOf("3.0", "3.11", "4.0", "4.1", "5.0").forEach {
            val release = DatabaseVersion.locateLatestOSSRelease(it)
            assertThat(release).startsWith("$it.")
            assertThat(release).isEqualTo(Network.bundledLatestRelease(it))
        }
        assertThat(DatabaseVersion.latest50().toString()).startsWith("5.0.")
        assertThat(DatabaseVersion.latest311().toString()).startsWith("3.11.")
    }

    @Test
    fun latestDseReleasesComeFromTheBundledListWhenOffline() {
        assertThat(DatabaseVersion.latestDSE51().toString()).startsWith("5.1.")
        assertThat(DatabaseVersion.latestDSE68().toString()).startsWith("6.8.")
        assertThat(DatabaseVersion.latestDSE69().toString()).startsWith("6.9.")
    }

    @Test
    fun theBaseCassandraYamlComesFromTheBundledCopyWhenOffline() {
        listOf("3.0", "3.11", "4.0", "4.1", "5.0").forEach {
            val version = DatabaseVersion.fromString(Network.bundledLatestRelease(it)!!)
            val yaml = CustomSettings.downloadBaseConfiguration(false, version)
            assertThat(yaml).describedAs("bundled cassandra.yaml of $it").contains("cluster_name")
            // and it has to be something the parser can read
            assertThat(CassandraYamlParser.parse(yaml).get("cluster_name")).isNotEmpty()
        }
    }

    @Test
    fun noBundledCopyIsAnError() {
        assertThat(Network.bundledText("cassandra-9.9.yaml")).isNull()
        assertThat(Network.bundledLatestRelease("9.9")).isNull()
    }
}
