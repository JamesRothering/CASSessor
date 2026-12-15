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

import com.datastax.montecristo.fileLoaders.Artifacts
import com.datastax.montecristo.fileLoaders.parsers.statistics.SSTableStatisticsParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Collection from DSE nodes and the sstable statistics, with the process line and sstablemetadata output of a DSE 6.8.66 node. */
class DseCollectTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // the datastax/dse-server:6.8.66 image, class path shortened
    private val dsePs = "      1 dse      /usr/lib/jvm/java-8-openjdk-amd64/jre//bin/java -Ddse.server_process -Xmx1G " +
        "-Dcassandra.config.loader=com.datastax.bdp.config.DseConfigurationLoader -Dcassandra.logdir=/var/log/cassandra " +
        "-Dcassandra.storagedir=/opt/dse/data -cp /opt/dse/resources/dse/conf:/opt/dse/lib/dse-core-6.8.66.jar:" +
        "/opt/dse/resources/cassandra/conf:/opt/dse/resources/cassandra/lib/dse-db-all-6.8.66.jar:/opt/dse/resources/solr/conf " +
        "com.datastax.bdp.DseModule"

    private val dseOutput = javaClass.getResource("/collect/sstablemetadata-dse-6.8.txt")!!.readText()

    @Test
    fun findsTheLocationsOfADseTarballInstall() {
        val p = CassandraProcess.parse(dsePs)!!
        assertThat(p.isDse).isTrue()
        assertThat(p.dseHome).isEqualTo("/opt/dse")
        assertThat(p.home).isEqualTo("/opt/dse")
        assertThat(p.dseConfigDirectoryCandidates()).contains("/opt/dse/resources/dse/conf", "/etc/dse")
        assertThat(p.configDirectoryCandidates()).contains("/opt/dse/resources/cassandra/conf")
        assertThat(p.nodetoolCandidates().first()).isEqualTo("/opt/dse/bin/nodetool")
        assertThat(p.sstablemetadataCandidates()).contains("/opt/dse/resources/cassandra/tools/bin/sstablemetadata")
        assertThat(p.dsetoolCandidates().first()).isEqualTo("/opt/dse/bin/dsetool")
        // DSE's storagedir need not exist: /var/lib/cassandra is a candidate too
        assertThat(p.storageDirectoryCandidates()).containsExactly("/opt/dse/data", "/var/lib/cassandra")
    }

    @Test
    fun apacheCassandraHasNoDseHome() {
        val p = CassandraProcess.parse("  1 cassandra java -cp /opt/cassandra/conf:/opt/cassandra/lib/apache-cassandra-5.0.6.jar org.apache.cassandra.service.CassandraDaemon")!!
        assertThat(p.dseHome).isNull()
        assertThat(p.home).isEqualTo("/opt/cassandra")
        assertThat(p.sstablemetadataCandidates().first()).isEqualTo("/opt/cassandra/tools/bin/sstablemetadata")
    }

    @Test
    fun splitsTheOutputPerSSTableAndMasksKeys() {
        val folder = tmp.newFolder("sstable-statistics")
        val written = SSTableMetadataOutput.split("WARN  07:12:56,925 Could not determine the IO queue depth\n$dseOutput", folder)
        assertThat(written).isEqualTo(2)
        val orders = File(folder, "shop/orders-e9196eb0f85611f1bc9039ad851e86eb/bb-1-bti-Statistics.txt")
        val products = File(folder, "shop/products-e8f767c0f85611f1bc9039ad851e86eb/bb-1-bti-Statistics.txt")
        assertThat(orders).exists()
        assertThat(products).exists()
        val text = orders.readText()
        assertThat(text).startsWith("SSTable: /var/lib/cassandra/data/shop/orders-")
        assertThat(text).doesNotContain("customer-alice").doesNotContain("e937f330").doesNotContain("WARN")
        assertThat(text).contains("First token: 115142356191716467 (****)", "covered clusterings: ****", "totalRows: 1", "Repaired at: 0")
        // the next sstable's part is not in this one
        assertThat(text).doesNotContain("products")
    }

    @Test
    fun theAnalysisReadsTheSplitFiles() {
        val folder = tmp.newFolder("sstable-statistics")
        SSTableMetadataOutput.split(dseOutput, folder)
        val files = folder.walkTopDown().filter { it.name.endsWith("-Statistics.txt") }.toList()
        val stats = SSTableStatisticsParser.parse(files)
        assertThat(stats.getRowCount("shop.products")).isEqualTo(2)
        assertThat(stats.getRowCount("shop.orders")).isEqualTo(1)
        assertThat(stats.data.none { it.incrementallyRepaired }).isTrue()
    }

    @Test
    fun masksKeysInTheOtherFormats() {
        val text = "First token: -9 (key=6b657931)\nLast token: 9 (key=6b657932)\nminClusteringValues: [alice]\nmaxClusteringValues: [bob]\ntotalRows: 3"
        val masked = Redactor.sstableMetadata(text)
        assertThat(masked).doesNotContain("6b657931", "6b657932", "alice", "bob")
        assertThat(masked).contains("First token: -9 (****)", "minClusteringValues: ****", "totalRows: 3")
    }

    @Test
    fun aTextFileIsPreferredToItsDbFileButOtherDbFilesAreKept() {
        val dir = tmp.newFolder("sstable-statistics", "ks", "t-1")
        val txt = File(dir, "nb-1-big-Statistics.txt")
        val converted = File(dir, "nb-1-big-Statistics.db")
        val other = File(dir, "nb-2-big-Statistics.db")
        val chosen = Artifacts.preferTextStatistics(listOf(txt), listOf(converted, other))
        assertThat(chosen as List<File>).containsExactlyInAnyOrder(txt, other)
    }

    private fun dseNode(extra: List<Pair<String, String?>> = emptyList()) = FakeShell(extra + listOf(
        "ps -eo" to "$dsePs\n",
        // no data/ under /opt/dse/data: the storage directory is /var/lib/cassandra
        "'/opt/dse/data' '/var/lib/cassandra'; do if [ -e \"\$d/data\" ]" to "/var/lib/cassandra\n",
        "\$d/cassandra.yaml" to "/opt/dse/resources/cassandra/conf\n",
        "\$d/dse.yaml" to "/opt/dse/resources/dse/conf\n",
        "cat '/opt/dse/resources/cassandra/conf/cassandra.yaml'" to "cluster_name: Test\ndata_file_directories:\n",
        "cat '/opt/dse/resources/dse/conf/dse.yaml'" to "max_solr_concurrency_per_core: 2\nconfig_encryption_key_name: k\nldap_options:\n  search_password: hunter2\n",
        "command -v sstablemetadata" to null,
        "for n in '/opt/dse/tools/bin/sstablemetadata'" to "/opt/dse/resources/cassandra/tools/bin/sstablemetadata\n",
        "xargs -0 -r -n 500 '/opt/dse/resources/cassandra/tools/bin/sstablemetadata'" to dseOutput,
        "/var/lib/cassandra/data/solr.data'; do" to "shop.products\nnot-a-core\n",
        "for n in '/opt/dse/bin/dsetool'" to "/opt/dse/bin/dsetool\n",
        "get_core_config 'shop.products'" to "some warning\n<?xml version=\"1.0\"?>\n<config><indexConfig><rt>false</rt></indexConfig></config>\n"
    ))

    @Test
    fun collectsADseNode() {
        val shell = dseNode()
        val node = File(tmp.root, "extracted/dse1")
        NodeCollector(shell, CollectOptions(skipLogs = true)).collect(node)

        assertThat(File(node, "conf/dse.yaml").readText()).contains("max_solr_concurrency_per_core").doesNotContain("hunter2")
        // the data directory is the one that exists, not /opt/dse/data
        assertThat(shell.scripts.any { it.contains("find '/var/lib/cassandra/data' -mindepth 3") }).isTrue()
        assertThat(File(node, "sstable-statistics/shop/products-e8f767c0f85611f1bc9039ad851e86eb/bb-1-bti-Statistics.txt").readText()).contains("totalRows: 2")
        assertThat(File(node, "sstable-statistics/sstablemetadata.out")).doesNotExist()
        assertThat(File(node, "solr/shop.products/solrconfig.xml").readText()).startsWith("<?xml").contains("<rt>false</rt>")
        assertThat(File(node, "solr/not-a-core")).doesNotExist()
        val log = File(node, "collection.log").readText()
        assertThat(log).contains("OK   sstable-statistics/  2 sstables", "OK   solr/shop.products/solrconfig.xml")
    }

    @Test
    fun aCoreConfigThatIsNotXmlIsNotKept() {
        val shell = dseNode(listOf("get_core_config 'shop.products'" to "Unable to connect to DSE server\n"))
        val node = File(tmp.root, "extracted/dse1")
        NodeCollector(shell, CollectOptions(skipLogs = true)).collect(node)
        assertThat(File(node, "solr/shop.products/solrconfig.xml")).doesNotExist()
        assertThat(File(node, "collection.log").readText()).contains("FAIL solr/shop.products/solrconfig.xml  dsetool gave no solrconfig: Unable to connect")
    }

    @Test
    fun withoutSstablemetadataTheStatisticsFilesAreCopied() {
        // a tar of ks/t-1/nb-1-big-Statistics.db, made here, stands for the node's
        val source = tmp.newFolder("node-data")
        File(source, "ks/t-1").mkdirs()
        File(source, "ks/t-1/nb-1-big-Statistics.db").writeText("binary")
        val tar = File(tmp.root, "stats.tar")
        assertThat(runProcess(listOf("tar", "-cf", tar.absolutePath, "-C", source.absolutePath, "ks"), File(tmp.root, "tar.out"), 30).ok).isTrue()
        val shell = object : NodeShell {
            override val target = "fake"
            override val sudoAllowed = false
            override val address: String? = null
            val delegate = dseNode(listOf("for n in '/opt/dse/tools/bin/sstablemetadata'" to null))
            override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean): ShellResult {
                if (script.contains("tar --null -T - -cf -")) { output.parentFile.mkdirs(); tar.copyTo(output, true); return ShellResult(0, "") }
                return delegate.run(script, output, timeoutSeconds, sudo)
            }
        }
        val node = File(tmp.root, "extracted/dse1")
        NodeCollector(shell, CollectOptions(skipLogs = true)).collect(node)
        assertThat(File(node, "sstable-statistics/ks/t-1/nb-1-big-Statistics.db").readText()).isEqualTo("binary")
        assertThat(File(node, "sstable-statistics/statistics.tar")).doesNotExist()
        assertThat(File(node, "collection.log").readText()).contains("sstablemetadata not found", "copied 1 Statistics.db files")
    }

    private val bean = "{\n    \"name\" : \"org.apache.cassandra.metrics:type=Table,name=X\",\n    \"Mean\" : NaN\n  }"

    @Test
    fun aCompleteDumpIsKeptWithItsNaNValues() {
        val file = tmp.newFile("jmx_dump.json")
        file.writeText("banner\n{\n  \"beans\" : [ $bean ]\n}\n")
        assertThat(JmxDump.beans(file)).isEqualTo(bean)
        file.writeText("{\n  \"beans\" : [ $bean, {\n    \"name\" : \"cut\",\n    \"Mean\" : ")
        assertThat(JmxDump.beans(file)).isNull()
    }

    @Test
    fun aDumpThatStopsHalfWayIsRedoneDomainByDomain() {
        // DSE Search: the full dump stops at Tomcat's WebappLoader, exit 2, after some beans
        val shell = dseNode(listOf(
            "sjk mxdump -q 'org.apache.cassandra.*:*'" to "{\"beans\" : [ $bean ]}",
            "sjk mxdump -q 'java.lang:*'" to "{\"beans\" : [ {\"name\" : \"java.lang:type=Memory\"} ]}",
            "sjk mxdump -q 'java.nio:*'" to "nodetool failed",
            "command -v nodetool" to "/opt/dse/bin/nodetool\n",
            "sjk mxdump" to "{\n  \"beans\" : [ $bean, {\n  \"name\" : \"Catalina:type=Loader\",\n  \"Mean\" : "
        ))
        val node = File(tmp.root, "extracted/dse1")
        NodeCollector(shell, CollectOptions(skipLogs = true, skipSSTableStatistics = true)).collect(node)
        val dump = File(node, "jmx_dump.json")
        assertThat(JmxDump.beans(dump)).contains("org.apache.cassandra.metrics", "java.lang:type=Memory").doesNotContain("Catalina")
        assertThat(dump.readText()).startsWith("{\"beans\"")
        assertThat(File(node, "jmx_dump.part")).doesNotExist()
        assertThat(File(node, "collection.log").readText()).contains("OK   jmx_dump.json  the full dump failed", "dumped 2 domains one by one, missing java.nio:*")
    }

    @Test
    fun toolsRunWithTheJavaOfTheNodeWhenTheSessionHasNoJavaHome() {
        assertThat(CassandraProcess.parse(dsePs)!!.javaHome).isEqualTo("/usr/lib/jvm/java-8-openjdk-amd64/jre")
        assertThat(CassandraProcess.parse("  1 cassandra java -cp /x org.apache.cassandra.service.CassandraDaemon")!!.javaHome).isNull()
        val shell = dseNode(listOf("command -v nodetool" to "/opt/dse/bin/nodetool\n"))
        NodeCollector(shell, CollectOptions(skipLogs = true)).collect(File(tmp.root, "extracted/dse1"))
        val prefix = "[ -n \"\$JAVA_HOME\" ] || JAVA_HOME='/usr/lib/jvm/java-8-openjdk-amd64/jre'; export JAVA_HOME; "
        assertThat(shell.scripts.filter { it.contains("'/opt/dse/bin/nodetool' status") }).allMatch { it.startsWith(prefix) }
        assertThat(shell.scripts.filter { it.contains("xargs -0") || it.contains("get_core_config") }).isNotEmpty.allMatch { it.startsWith(prefix) }
        // once per script: a second one after `||` would make cfstats run after a tablestats that worked (and fail on 5.0)
        val stats = shell.scripts.single { it.contains("tablestats") }
        assertThat(stats).isEqualTo(prefix + "'/opt/dse/bin/nodetool' tablestats || '/opt/dse/bin/nodetool' cfstats")
    }

    @Test
    fun skipSSTableStatistics() {
        val shell = dseNode()
        NodeCollector(shell, CollectOptions(skipLogs = true, skipSSTableStatistics = true)).collect(File(tmp.root, "extracted/dse1"))
        assertThat(shell.scripts.none { it.contains("Statistics.db") }).isTrue()
    }
}
