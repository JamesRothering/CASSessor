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

import com.datastax.montecristo.commands.Collector
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A node that answers scripts from a table: the first rule whose key is in the script gives the output. */
class FakeShell(
    private val rules: List<Pair<String, String?>>,
    override val sudoAllowed: Boolean = false,
    override val address: String? = null
) : NodeShell {
    override val target = "fake"
    val scripts = mutableListOf<String>()

    override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean): ShellResult {
        scripts.add(script)
        output.parentFile?.mkdirs()
        val answer = rules.firstOrNull { script.contains(it.first) }?.second
        return if (answer == null) {
            output.writeText("")
            ShellResult(1, "not found")
        } else {
            output.writeText(answer)
            ShellResult(0, "")
        }
    }
}

class CollectorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val packagePs = "  1234 cassandra /usr/lib/jvm/java-11-openjdk-amd64/bin/java -ea -Xms8G -Xmx8G " +
        "-Dcassandra.config=file:///etc/cassandra/cassandra.yaml -Dcassandra.logdir=/var/log/cassandra " +
        "-Dcassandra.storagedir=/var/lib/cassandra -cp /etc/cassandra:/usr/share/cassandra/lib/apache-cassandra-4.1.12.jar " +
        "org.apache.cassandra.service.CassandraDaemon"

    private val tarballPs = "  987 cass /opt/jdk11/bin/java -Xmx4G -Dcassandra.logdir=/opt/cassandra/logs " +
        "-cp /opt/cassandra/conf:/opt/cassandra/lib/apache-cassandra-4.1.12.jar:/opt/cassandra/lib/* " +
        "org.apache.cassandra.service.CassandraDaemon"

    @Test
    fun parsesAPackageInstall() {
        val p = CassandraProcess.parse("    1 root /sbin/init\n$packagePs\n")!!
        assertThat(p.pid).isEqualTo(1234)
        assertThat(p.user).isEqualTo("cassandra")
        assertThat(p.java).isEqualTo("/usr/lib/jvm/java-11-openjdk-amd64/bin/java")
        assertThat(p.configDirectoryCandidates().first()).isEqualTo("/etc/cassandra")
        assertThat(p.logDirectoryCandidates().first()).isEqualTo("/var/log/cassandra")
        assertThat(p.storageDirectory()).isEqualTo("/var/lib/cassandra")
        assertThat(p.isDse).isFalse()
    }

    @Test
    fun parsesATarballInstall() {
        val p = CassandraProcess.parse(tarballPs)!!
        assertThat(p.home).isEqualTo("/opt/cassandra")
        assertThat(p.configDirectoryCandidates().first()).isEqualTo("/opt/cassandra/conf")
        assertThat(p.nodetoolCandidates().first()).isEqualTo("/opt/cassandra/bin/nodetool")
        assertThat(p.storageDirectory()).isEqualTo("/opt/cassandra/data")
    }

    @Test
    fun noCassandraProcess() {
        assertThat(CassandraProcess.parse("    1 root /sbin/init\n  22 me bash\n")).isNull()
    }

    @Test
    fun redactsSecretsInYaml() {
        val yaml = "server_encryption_options:\n  keystore_password: s3cret\n  truststore_password: \"x y\"\n# keystore_password: kept as a comment\ncluster_name: Test\n"
        val redacted = Redactor.yaml(yaml)
        assertThat(redacted).doesNotContain("s3cret").doesNotContain("x y")
        assertThat(redacted).contains("  keystore_password: ****").contains("cluster_name: Test").contains("# keystore_password: kept as a comment")
        // settings whose names only contain a secret-like word are kept
        val settings = "num_tokens: 16\ninitial_token: 42\nallocate_tokens_for_local_replication_factor: 3\ncredentials_validity: 2000ms\npassword: x\nclient_secret: y\nldap_search_password: z\n"
        val kept = Redactor.yaml(settings)
        assertThat(kept).contains("num_tokens: 16", "initial_token: 42", "allocate_tokens_for_local_replication_factor: 3", "credentials_validity: 2000ms")
        assertThat(kept).contains("password: ****", "client_secret: ****", "ldap_search_password: ****").doesNotContain(": x", ": y", ": z")
    }

    @Test
    fun redactsSecretsInCommandLinesAndEnvironment() {
        val ps = "me 1 nodetool -u admin -pw hunter2 status\nme 2 java -Djavax.net.ssl.keyStorePassword=abc -Dother=1"
        val redacted = Redactor.commandLines(ps)
        assertThat(redacted).doesNotContain("hunter2").doesNotContain("abc").contains("-Dother=1").contains("-u admin")
        val env = Redactor.environment("PATH=/usr/bin\nCASSANDRA_PASSWORD=pw\nAWS_SECRET_ACCESS_KEY=k\n")
        assertThat(env).contains("PATH=/usr/bin").doesNotContain("=pw").doesNotContain("=k")
    }

    @Test
    fun sshCommandQuotesTheScriptAsOneArgument() {
        val command = SshShell("node1", "ops", listOf("-J", "bastion")).command("echo 'a b' \$HOME", sudo = true)
        assertThat(command.subList(0, 3)).containsExactly("ssh", "-o", "BatchMode=yes")
        assertThat(command).contains("-J", "bastion", "ops@node1")
        val remote = command.last()
        assertThat(remote).startsWith("sh -c '")
        assertThat(remote).contains("sudo -n sh -c")
        // the script runs locally with the same quoting, so check the round trip with a real shell
        val out = tmp.newFile()
        val result = runProcess(listOf("sh", "-c", "printf '%s' ${shellQuote("echo 'a b' \$HOME")}"), out, 10)
        assertThat(result.ok).isTrue()
        assertThat(out.readText()).isEqualTo("echo 'a b' \$HOME")
    }

    @Test
    fun selectsTheNewestLogsWithinTheLimit() {
        val collector = NodeCollector(FakeShell(emptyList()), CollectOptions())
        val listing = "900 system.log\n500 system.log.1.zip\n500 system.log.2.zip\n"
        assertThat(collector.selectLogs(listing, 1500)).containsExactly("system.log", "system.log.1.zip")
        // the current log is copied even when it is over the limit on its own
        assertThat(collector.selectLogs(listing, 100)).containsExactly("system.log")
    }

    @Test
    fun findsTheNodesInNodetoolStatus() {
        val status = """
            Datacenter: dc1
            ===============
            Status=Up/Down
            |/ State=Normal/Leaving/Joining/Moving
            --  Address    Load       Tokens  Owns (effective)  Host ID                               Rack
            UN  10.0.0.1   1.2 GiB    16      100.0%            6f0a6c1e-0000-0000-0000-000000000001  rack1
            DN  10.0.0.2   1.1 GiB    16      100.0%            6f0a6c1e-0000-0000-0000-000000000002  rack1
        """.trimIndent()
        assertThat(Collector.parseStatusAddresses(status)).containsExactly("10.0.0.1", "10.0.0.2")
    }

    @Test
    fun foldersAreUniqueAndHaveNoUnderscore() {
        val collector = Collector(tmp.root, CollectOptions())
        assertThat(collector.folderFor("node_1.example.com").name).isEqualTo("node-1.example.com")
        assertThat(collector.folderFor("node_1.example.com").name).isEqualTo("node-1.example.com-2")
    }

    @Test
    fun collectsANodeIntoTheLayoutTheAnalysisReads() {
        val zipped = tmp.newFile("system.log.1.zip")
        ZipOutputStream(zipped.outputStream()).use { it.putNextEntry(ZipEntry("system.log.1")); it.write("old line\n".toByteArray()) }
        val shell = object : NodeShell {
            override val target = "fake"
            override val sudoAllowed = false
            override val address: String? = null
            val delegate = FakeShell(listOf(
                "ps -eo" to "$packagePs\n",
                "\$d/cassandra.yaml" to "/etc/cassandra\n",
                "\$d/system.log" to "/var/log/cassandra\n",
                "cat '/etc/cassandra/cassandra.yaml'" to "cluster_name: Test\ndata_file_directories:\n  - /data/cassandra\nkeystore_password: secret\n",
                "cat '/etc/cassandra/logback.xml'" to "<configuration/>",
                "ls -1 jvm*.options" to "jvm-server.options\njvm11-server.options\n",
                "jvm-server.options" to "-Xss256k\n",
                "jvm11-server.options" to "-XX:+UseG1GC\n",
                "command -v nodetool" to "/usr/bin/nodetool\n",
                "sjk mxdump" to "some banner\n{\"beans\" : [ ]}\n",
                "tablestats" to "Keyspace : ks\n",
                "nodetool' status" to "UN  10.0.0.1  ...\n",
                "nodetool' describecluster" to "Cluster Information:\n\tName: Test\n",
                "nodetool'" to "output\n",
                "hostname" to "node1\n",
                "df -P '" to "dm-0\n",
                "df -P |" to "Filesystem 1024-blocks Used Available Capacity Mounted on\n/dev/dm-0 100 50 50 50% /data\n",
                "ls -1t system.log" to "10 system.log\n20 system.log.1.zip\n",
                "cat '/var/log/cassandra/system.log'" to "INFO line\n",
                "ps auxww" to "cassandra 1234 java -pw secret\n",
                "/proc/meminfo" to "MemTotal: 100 kB\n",
                "read_ahead_kb" to "8\n",
                "scheduler" to "[none]\n",
                "curl" to null
            ))
            override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean): ShellResult {
                // the zip is binary: write its bytes as they are
                if (script.contains("cat '/var/log/cassandra/system.log.1.zip'")) {
                    output.parentFile.mkdirs(); zipped.copyTo(output, true); return ShellResult(0, "")
                }
                return delegate.run(script, output, timeoutSeconds, sudo)
            }
        }
        val node = File(tmp.root, "extracted/node1")
        val result = NodeCollector(shell, CollectOptions()).collect(node)

        assertThat(result.ok).isTrue()
        assertThat(File(node, "conf/cassandra.yaml").readText()).contains("cluster_name: Test").doesNotContain("secret")
        assertThat(File(node, "conf/jvm11-server.options")).exists()
        assertThat(File(node, "nodetool/describecluster").readText()).contains("Name: Test")
        assertThat(File(node, "nodetool/cfstats").readText()).contains("Keyspace")
        assertThat(File(node, "jmx_dump.json").readText()).startsWith("{\"beans\"")
        assertThat(File(node, "os/ps-aux").readText()).doesNotContain("secret")
        assertThat(File(node, "os/meminfo")).exists()
        assertThat(File(node, "os-metrics/disk_device.txt").readText()).startsWith("data dm-0")
        assertThat(File(node, "storage/read_ahead_kb-dm-0.txt").readText().trim()).isEqualTo("8")
        assertThat(File(node, "logs/system.log")).exists()
        assertThat(File(node, "logs/system.log.1").readText()).isEqualTo("old line\n")
        assertThat(File(node, "logs/system.log.1.zip")).doesNotExist()
        // failed steps leave no file and are in the log
        assertThat(File(node, "cloud")).doesNotExist()
        assertThat(File(node, "collection.log").readText()).contains("OK   conf/cassandra.yaml")
    }

    /** A node with cassandra.yaml but no cqlsh, as on a node where only the driver fallback can read the schema. */
    private fun nodeWithoutCqlsh(cqlshWorks: Boolean = false) = FakeShell(listOf(
        "ps -eo" to "$packagePs\n",
        "\$d/cassandra.yaml" to "/etc/cassandra\n",
        "cat '/etc/cassandra/cassandra.yaml'" to "cluster_name: Test\nrpc_address: 0.0.0.0\nbroadcast_rpc_address: 10.0.0.5\nnative_transport_port: 9142\n",
        "command -v cqlsh" to (if (cqlshWorks) "/usr/bin/cqlsh\n" else null),
        "DESCRIBE SCHEMA" to (if (cqlshWorks) "CREATE KEYSPACE ks WITH replication = {};\n" else null),
        "hostname" to "node1\n",
        "curl" to null
    ), address = "10.0.0.6")

    @Test
    fun cqlAddressesComeFromTheYamlAndTheShellWithTheYamlPort() {
        val collector = NodeCollector(nodeWithoutCqlsh(), CollectOptions(skipLogs = true))
        collector.collect(File(tmp.root, "extracted/node1"))
        // 0.0.0.0 is a listening address, not one to connect to
        assertThat(collector.cqlAddresses().map { "${it.hostString}:${it.port}" }).containsExactly("10.0.0.5:9142", "10.0.0.6:9142")
        assertThat(collector.cqlAddresses(9042).map { it.port }).containsOnly(9042)
    }

    @Test
    fun schemaFallsBackToTheDriverWhenCqlshDoesNotWork() {
        val asked = mutableListOf<String>()
        val withDriver = Collector(tmp.root, CollectOptions(skipLogs = true), cql = CqlOptions(user = "reader"), driverSchema = { addresses, options, target ->
            asked.addAll(addresses.map { "${it.hostString}:${it.port}" })
            assertThat(options.user).isEqualTo("reader")
            target.writeText("CREATE KEYSPACE ks WITH replication = {};\n")
            null
        })
        withDriver.collect(listOf(nodeWithoutCqlsh()))
        assertThat(asked).containsExactly("10.0.0.5:9142", "10.0.0.6:9142")
        assertThat(File(tmp.root, "schema.cql").readText()).contains("CREATE KEYSPACE ks")
    }

    @Test
    fun driverIsNotUsedWhenCqlshWorks() {
        var driverUsed = false
        Collector(tmp.root, CollectOptions(skipLogs = true), driverSchema = { _, _, _ -> driverUsed = true; null })
            .collect(listOf(nodeWithoutCqlsh(cqlshWorks = true)))
        assertThat(driverUsed).isFalse()
        assertThat(File(tmp.root, "schema.cql").readText()).contains("CREATE KEYSPACE ks")
    }

    @Test
    fun aFailedDriverLeavesNoSchemaFile() {
        val messages = mutableListOf<String>()
        Collector(tmp.root, CollectOptions(skipLogs = true), progress = { messages.add(it) }, driverSchema = { _, _, target ->
            target.writeText("partial")
            "10.0.0.5:9142: authentication failed"
        }).collect(listOf(nodeWithoutCqlsh()))
        assertThat(File(tmp.root, "schema.cql")).doesNotExist()
        assertThat(messages.joinToString("\n")).contains("authentication failed").contains("schema: NOT collected")
    }

    @Test
    fun saysWhyASeedGaveNoNodes() {
        val unreachable = object : NodeShell {
            override val target = "seed"
            override val sudoAllowed = false
            override val address: String? = null
            override fun run(script: String, output: File, timeoutSeconds: Long, sudo: Boolean) = ShellResult(255, "Host key verification failed.")
        }
        assertThat(Collector.whyNoNodes(unreachable)).isEqualTo("cannot run a command there: Host key verification failed.")
        assertThat(Collector.whyNoNodes(FakeShell(listOf("true" to "")))).startsWith("nodetool status listed no nodes")
    }
}
