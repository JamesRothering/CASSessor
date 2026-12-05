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

import com.datastax.montecristo.helpers.Utils
import com.datastax.montecristo.logs.Searcher
import com.datastax.montecristo.model.Cluster
import com.datastax.montecristo.model.ConfigSource
import com.datastax.montecristo.model.profiles.ExecutionProfile
import com.datastax.montecristo.sections.DocumentSection
import com.datastax.montecristo.sections.structure.Recommendation
import com.datastax.montecristo.sections.structure.RecommendationType
import com.datastax.montecristo.sections.structure.near

class StreamingSettings : DocumentSection {

    /**
    Check the streaming throughput and advise to move back to default if different.
    Check the streaming timeout and advise to set to 1 day if different.
     */

    override fun getDocument(
        cluster: Cluster,
        logSearcher: Searcher,
        recs: MutableList<Recommendation>,
        executionProfile: ExecutionProfile
    ): String {
        val customParts = StringBuilder()
        val args = super.createDocArgs(cluster)
        val streamingThroughput = cluster.getUnitSetting("stream_throughput_outbound", ConfigSource.CASS, DEFAULT_STREAMING_THROUGHPUT_BYTES_PER_SEC.toString(), DEFAULT_STREAMING_THROUGHPUT)
        val streamingTimeout = cluster.getSetting("streaming_socket_timeout_in_ms", ConfigSource.CASS, "86400000")

        // Throughput section
        customParts.append(Utils.formatCassandraYamlSetting(streamingThroughput))
        // Timeout section
        customParts.append(Utils.formatCassandraYamlSetting(streamingTimeout))
        args["streaming"] = customParts.toString()

       if (!isDefaultStreamingThroughput(streamingThroughput.getSingleValue())) {
            recs.near(RecommendationType.CONFIGURATION,streamingThroughputRecommendation(streamingThroughput.name))
        }

        if (DEFAULT_STREAMING_TIMEOUT != streamingTimeout.getSingleValue()) {
            recs.near(RecommendationType.CONFIGURATION,streamingTimeoutRecommendation)
        }

        return compileAndExecute("configuration/configuration_streaming.md", args)
    }

    private fun streamingThroughputRecommendation(name: String) = "We recommend setting `$name` to its default value of ${DEFAULT_STREAMING_THROUGHPUT}Mb/s as raising it could lead to streaming failures and nodes getting overloaded during repair sessions."
    private val streamingTimeoutRecommendation = "We recommend setting `streaming_socket_timeout_in_ms` to its default of $DEFAULT_STREAMING_TIMEOUT in order to give streams enough time to succeed but prevent sessions from getting stuck forever."

    // 200 megabits per second, which is the default before 4.1. From 4.1 the default is 24MiB/s, which is
    // 25165824 bytes per second, the same to within 1%.
    private fun isDefaultStreamingThroughput(bytesPerSecond: String): Boolean {
        val value = bytesPerSecond.toLongOrNull() ?: return false
        return value == DEFAULT_STREAMING_THROUGHPUT_BYTES_PER_SEC || value == DEFAULT_STREAMING_THROUGHPUT_41_BYTES_PER_SEC
    }

    companion object {
        private const val DEFAULT_STREAMING_THROUGHPUT_BYTES_PER_SEC = 25_000_000L
        private const val DEFAULT_STREAMING_THROUGHPUT_41_BYTES_PER_SEC = 25_165_824L
        private const val DEFAULT_STREAMING_THROUGHPUT = "200"
        private const val DEFAULT_STREAMING_TIMEOUT = "86400000"
    }

}
