> **CASSessor is a maintained fork of [datastax-labs/Montecristo](https://github.com/datastax-labs/Montecristo).**
> The analysis tool, its reports and the way it is run are the upstream ones and the credit for them belongs to the
> upstream authors (see [HISTORY.md](HISTORY.md)); the license is unchanged (Apache License 2.0, see [LICENSE.md](LICENSE.md)).
> This fork carries the changes that upstream has open and not yet merged, and fixes for upstream issues.
>
> **What this fork adds** (see [CHANGELOG.md](CHANGELOG.md) for details)
>
> Upstream pull requests adopted (authors of the commits preserved):
>
> - [#19](https://github.com/datastax-labs/Montecristo/pull/19) Java 11 and security fixes
> - [#22](https://github.com/datastax-labs/Montecristo/pull/22) dse-stats-converter fix and dependency upgrades
> - [#23](https://github.com/datastax-labs/Montecristo/pull/23) 5.0+ improvements, no more `read_repair_chance` checks on 5.0+
> - [#17](https://github.com/datastax-labs/Montecristo/pull/17) logback date formats in log files
> - [#20](https://github.com/datastax-labs/Montecristo/pull/20) parsing of units in cassandra.yaml (was a draft, completed here)
> - the `chrony-support` (chronyc sources in the NTP section) and `ip-addr-support` (`ip -o addr show`) branches
>
> Upstream issues fixed:
>
> - [#9](https://github.com/datastax-labs/Montecristo/issues/9) redacted keystore / truststore passwords (`****`) no longer break YAML parsing
> - [#11](https://github.com/datastax-labs/Montecristo/issues/11) unit test assertions that asserted nothing now assert
> - [#16](https://github.com/datastax-labs/Montecristo/issues/16) every unit based cassandra.yaml setting of Cassandra 4.1 / 5.0 is understood, see [Unit based settings](#unit-based-settings-and-conflicts)
> - [#21](https://github.com/datastax-labs/Montecristo/issues/21) a cassandra.yaml with a setting under both its legacy and new name is reported
> - [#15](https://github.com/datastax-labs/Montecristo/issues/15) offline mode, see [Offline mode](#offline-mode)
>
> **Build and run**
>
>     git clone https://github.com/JamesRothering/CASSessor.git && cd CASSessor
>     ./build.sh -D -t         # needs JDK 11 (JAVA_HOME or a standard install location); runs the tests.
>                              # -D skips dse-stats-converter, which needs DSE jars (see BUILD.md)
>     ./run.sh -h              # then analyse a diagnostic collection, see "Analysis" below
>
> **Collect from the nodes yourself** (no DataStax collector, no S3, nothing installed on the nodes), see [Collecting](#collecting-from-the-nodes):
>
>     ./run.sh collect my-cluster --seed node1.prod    # collects into ~/ds-discovery/my-cluster, then analyses
>
> or in two steps:
>
>     montecristo/build/install/montecristo/bin/montecristo collect ~/ds-discovery/my-cluster --seed node1.prod
>     ./run.sh my-cluster
>
> Building and installing, including the optional DSE stats converter, is described in [BUILD.md](BUILD.md).
> Issues for this fork: <https://github.com/JamesRothering/CASSessor/issues>.

---

# Discovery Analysis Tools

Montecristo is an analysis tool to help with discovery of a Cassandra / HCD / DSE Cluster.

It generates comprehensive Health Discovery reports from diagnostics collected from the [Diagnostic Collector for Apache Cassandra, DSE, HCD](https://github.com/datastax/diagnostic-collection/).

Installation and setup found at [bottom of document](#InstallAndSetup).

## Analysis

**Arguments**:
**`ISSUE_FOLDER`**

The folder name that will be created under `~/ds-discovery/` to store artifacts and analysis results. This is typically a ticket ID or identifier for the cluster being analyzed.

**`ENCRYPTION_KEY_PATH`** (optional)

Path to the encryption key file. Some diagnostic-collection bundles come with an encryption key in the format `<PROJECT_ID>_secret.key`. When used during collection, the output files will have a .enc extension on them. The argument only needs to be provided when encrypted artifacts are present.

---

### Running Analysis with Local Artifacts

**First time setup:** Build the tools before running analysis:

    ./build.sh

For DSE statistics conversion support, provide a DSE 6.8.x tarball:

    ./build.sh -d /path/to/dse-6.8.x-bin.tar.gz

Then analyze artifacts from a local directory:

    # Copy artifacts from local directory
    ./run.sh -c /path/to/local/artifacts $ISSUE_FOLDER $ENCRYPTION_KEY_PATH

Or if artifacts are already in `~/ds-discovery/$ISSUE_FOLDER/artifacts`:

    # Run analysis on existing artifacts
    ./run.sh $ISSUE_FOLDER $ENCRYPTION_KEY_PATH

The above will:

- Decrypt the artifacts if encrypted (`bad decrypt` errors can be ignored as there's a fallback method that triggers automatically)
- Decompress the artifacts to `~/ds-discovery/<ISSUE_FOLDER>/extracted`
- Generate the metrics sqlite db from the extracted `metrics.jmx` files under `~/ds-discovery/<ISSUE_FOLDER>/metrics.db`. This needs to be generated only once, but can be overwritten if need be on subsequent runs
- Recompile Montecristo
- Perform the Montecristo analysis and generate a markdown report
- Start a Hugo server with the report

If there is a need to re-run the analysis after a modification was made in Montecristo, use the `-e` flag to skip download and extraction:

    ./run.sh -e $ISSUE_FOLDER $ENCRYPTION_KEY_PATH


Once the analysis is done, you should see the list of generated recommendations in the console output and the following lines:  

```
Environment: "development"
Serving pages from memory
Running in Fast Render Mode. For full rebuilds on change: hugo server --disableFastRender
Web Server is available at http://localhost:1313/ (bind address 127.0.0.1)
Press Ctrl+C to stop
```


## Collecting from the nodes

`montecristo collect <DIR>` gathers everything the analysis reads straight from the nodes, into `<DIR>/extracted/<hostname>/`
and `<DIR>/schema.cql`; then `./run.sh <issue>` (with `<DIR>` = `~/ds-discovery/<issue>`) or `montecristo metrics <DIR>` and
`montecristo discovery <DIR>` analyse it. `./run.sh collect <issue> <collect options>` does both: it collects into
`~/ds-discovery/<issue>` (or `$DS_DISCOVERY_DIR/<issue>`) and analyses. `run.sh` recognises collect output by its
`collection-summary.txt` and skips the download, decryption, extraction and statistics conversion steps of the
DataStax collector's artifacts, so it needs neither the DSE jars nor any answers. Run it from a machine inside the firewall that can SSH to the nodes:

    montecristo collect ~/ds-discovery/prod-2026-12 --seed 10.0.0.11                 # finds the other nodes with nodetool status
    montecristo collect DIR --hosts node1,node2,node3 --ssh-user ops --ssh-option=-J --ssh-option=bastion
    montecristo collect DIR --hosts-file nodes.txt --sudo --nodetool-args "-u monitor -pwf /etc/cassandra/jmx.password" --cqlsh-args "--ssl"

or on a node, without SSH, and copy the directory back (repeat per node into the same directory, or merge the `extracted/` folders):

    montecristo collect --local /tmp/cassessor-collection

How it works:

- **SSH** is the system `ssh` client in batch mode: keys, the agent, `~/.ssh/config` aliases and jump hosts work as they do for you;
  a node that would ask for a password or an unknown host key fails instead of hanging. `--sudo` retries a refused read with `sudo -n` (never prompts).
- **Read only.** Nothing is installed or changed on the nodes. The installation (package or tarball) is found from the running
  Cassandra process: its config, log and data directories and its nodetool; `--conf-dir`, `--log-dir`, `--nodetool` and `--cqlsh` override.
- **Metrics** come from `nodetool sjk mxdump` (Cassandra 4.0+), which reaches JMX the way nodetool does, so no JMX port has to be open to the
  network. Before 4.0, or when it fails, the analysis uses `nodetool tablestats`.
- **Schema** with `cqlsh -e 'DESCRIBE SCHEMA'` on the first node where cqlsh connects (localhost, then the node's rpc/listen address).
  When cqlsh works on no node (none installed, no Python, or the cqlsh of Cassandra 4.1 and earlier on Python 3.12+, which fails with
  `No module named 'six.moves'`), collect reads the schema itself over CQL from the machine it runs on, with the Java driver, at the
  nodes' `broadcast_rpc_address`/`rpc_address` and then the address it reaches them at, on `native_transport_port` (9042 by default).
  That needs the CQL port reachable from this machine and, when the cluster has authentication, `--cql-user reader --cql-password-file FILE`;
  `--cql-ssl` for client TLS (trust store with `JAVA_OPTS="-Djavax.net.ssl.trustStore=... -Djavax.net.ssl.trustStorePassword=..."`),
  `--cql-port` to override the port. The report reads this schema the same as cqlsh's. As a last resort, put the output of
  `DESCRIBE SCHEMA` in `<DIR>/schema.cql` yourself.
- **Logs:** the newest `system.log` files up to `--max-log-mb` (512 by default) per node, decompressed. `--skip-logs` to leave them.
- **SSTable statistics** (row counts, incremental repair) are read on the node by its own `sstablemetadata`, which reads the node's own
  format, so DSE 6 (`bti`) and Cassandra 5.0 sstables need no conversion and **no DSE jars** (dse-stats-converter is not needed after
  `collect`). One JVM start per 500 sstables. Partition keys and clustering values in its output are masked. When the node has no
  `sstablemetadata` (`--sstablemetadata` to give it), the `Statistics.db` files are copied instead, as the DataStax collector did.
  `--skip-sstable-statistics` to leave them.
- **DSE:** `dse.yaml` (package or tarball layout), and the `solrconfig.xml` of every DSE Search core with `dsetool get_core_config`
  (`--dsetool`, `--dsetool-args "-l user -p password"`). On a Search node one Tomcat JMX bean stops `sjk mxdump` half way; the
  domains the analysis reads are then dumped one by one.
- **Secrets are masked** (`****`) before anything is written: passwords in the yaml files, `-pw` and `-D...password=` in command lines,
  and password, secret and token variables in the environment.
- Tested end to end over SSH against 3-node Cassandra 4.1 and 5.0 clusters and a DSE 6.8 Search node in Docker:
  see [test/collect-e2e/README.md](test/collect-e2e/README.md), which also lists what is not covered yet.
- Every node folder has a `collection.log` of what was collected and what failed; `<DIR>/collection-summary.txt` sums up the nodes.
  A failed step only costs its section of the report.

## Offline mode

By default Montecristo fetches two things from the internet: the latest patch release of each Cassandra / DSE version (to tell
whether a cluster is current) and the stock `cassandra.yaml` of a version (to find the settings that were customised).
To run without a network connection use any of:

    montecristo discovery --offline ...
    MONTECRISTO_OFFLINE=true ./run.sh ...        # the environment variable is read by Montecristo itself
    JAVA_OPTS=-Dmontecristo.offline=true ...

Offline, the network is not touched and Montecristo uses copies bundled in the jar (`montecristo/src/main/resources/offline`):
the latest releases and `cassandra.yaml` for 3.0, 3.11, 4.0, 4.1 and 5.0, and the latest DSE 5.1, 6.8 and 6.9 releases. Those are as of when the
fork was last updated, so an offline report may compare a cluster with a release that is no longer the latest. The bundled copies are also the
fallback when a fetch fails while not in offline mode (a failed fetch used to stop the whole run); fetches time out after 10 seconds.
Refresh the bundled files when you update the supported versions.

## Unit based settings and conflicts

Cassandra 4.1 renamed many `cassandra.yaml` settings so that they take a value with units: `compaction_throughput_mb_per_sec: 64`
became `compaction_throughput: 64MiB/s`, `read_request_timeout_in_ms: 5000` became `read_request_timeout: 5s`,
`column_index_size_in_kb: 64` became `column_index_size: 64KiB`, and so on. Montecristo understands both forms for every such setting of Cassandra
4.1 and 5.0 (`UnitSettings.kt` is the list). A value is normalised to milliseconds, bytes or bytes per second, so that values can be compared however they were written, and
the report shows the value as written. A setting that is not set is reported with the default of the version.

Cassandra accepts both names and, when both are in cassandra.yaml, uses the one that is **last in the file** (CASSANDRA-17379). Montecristo notes the line
of every setting and, for Cassandra 4.1+, adds a *Conflicting settings* section to the report which lists each setting present under both names with
both values, their lines, the value in effect and the nodes concerned, and a recommendation to keep only one. When there is no such setting the section is not in the report.

Values that are redacted in the collected files (`keystore_password: ****`) are read as the text they are. Any other line of a yaml file that
cannot be parsed is skipped with a warning in the log, the rest of the file is still used.

## Document Generation

The Montecristo analysis creates folders named after time it runs and places them in the reports directory: 

```
$ ls -l reports/discovery_$date
drwxr-xr-x  18 zvo  staff  576 Jan  8 16:14 2018-01-08-13-51-59
```

Each of the run directories contains some markdown files:

```
montecristo % ls -l /Users/andrew.hogg/ds-discovery/TEST-123/reports/montecristo/content
total 2320
-rw-r--r--  1 andrew.hogg  staff   10028 24 May 13:24 001_summary.md
-rw-r--r--  1 andrew.hogg  staff     201 24 May 13:24 002_introduction.md
-rw-r--r--  1 andrew.hogg  staff      26 24 May 13:24 003_infrastructure_heading.md
-rw-r--r--  1 andrew.hogg  staff    1606 24 May 13:24 004_infrastructure_overview.md
-rw-r--r--  1 andrew.hogg  staff     260 24 May 13:24 005_infrastructure_path.md
-rw-r--r--  1 andrew.hogg  staff    1376 24 May 13:24 006_infrastructure_storage.md
-rw-r--r--  1 andrew.hogg  staff     149 24 May 13:24 007_infrastructure_swap.md
-rw-r--r--  1 andrew.hogg  staff    1401 24 May 13:24 008_infrastructure_ntp.md
-rw-r--r--  1 andrew.hogg  staff     579 24 May 13:24 009_infrastructure_java_version.md
-rw-r--r--  1 andrew.hogg  staff    1426 24 May 13:24 010_infrastructure_os_config_overview.md
-rw-r--r--  1 andrew.hogg  staff      20 24 May 13:24 011_configuration_heading.md
-rw-r--r--  1 andrew.hogg  staff     384 24 May 13:24 012_configuration_cassandra_version.md
-rw-r--r--  1 andrew.hogg  staff     751 24 May 13:24 013_configuration_custom_settings.md
```

Once the analysis process completes:
- Hugo launches the webserver for the results.
- Open [http://localhost:1313/final/](http://localhost:1313/final/) in your browser; should contain the freshly baked discovery document.
- Hit Cmd-A and Cmd-C to copy the whole content of the report.
- Create a new document in Google Docs or an editor of your choice with your chosen template.
- Paste the content into the new document.
- Wait until the paste completes (it can take a while, let the browser work).

Inspect all sections thoroughly and rule out any recommendation/section that doesn't seem relevant.

The discovery document should be completed with the schema analysis and reviewed carefully.

## View Report Manually

If you need to view the generated report again, you can run `hugo server` in the `discovery_$date` directory of given date:

```
/Users/andrew.hogg/ds-discovery/TEST-123/reports/montecristo % hugo server
Start building sites …
hugo v0.94.2+extended darwin/amd64 BuildDate=unknown

                   | EN
-------------------+-----
  Pages            | 78
  Paginator pages  |  0
  Non-page files   |  0
  Static files     |  8
  Processed images |  0
  Aliases          |  0
  Sitemaps         |  1
  Cleaned          |  0

Built in 184 ms
Watching for changes in /Users/andrew.hogg/ds-discovery/TEST-123/reports/montecristo/{content,layouts,themes}
Watching for config changes in /Users/andrew.hogg/ds-discovery/TEST-123/reports/montecristo/config.toml
Environment: "development"
Serving pages from memory
Running in Fast Render Mode. For full rebuilds on change: hugo server --disableFastRender
Web Server is available at http://localhost:1313/ (bind address 127.0.0.1)
Press Ctrl+C to stop
```

---
## <a name="InstallAndSetup"></a>Installing and Setup

These instructions tested on new/clean Windows install using WSL2 running Ubuntu 20.04. It has *not* been validated in Windows directly and is unlikely to work...

1. [OpenJDK 11 with HotSpot ](https://adoptium.net/releases.html?variant=openjdk11&jvmVariant=hotspot) must be the default `java`
    * On Ubuntu: `sudo apt install openjdk-11-jdk`
    * On OSX: `brew install --cask temurin@11`
2. [Docker Desktop](https://www.docker.com/products/docker-desktop) must be installed
3. Current user must be a member of the `docker` group
    * On Ubuntu: `sudo usermod -aG docker $(whoami)`
4. `hugo` and `zip` must be installed
    * On Ubuntu: `sudo apt install hugo zip`
    * On OSX: `brew install hugo`, `brew install zip` and `brew install unzip`
5. jq should be installed
   * On Ubuntu: `sudo apt install jq`
   * On OSX: `brew install jq`
6. To enable the conversion and reading of Datastax Enterprise sstablemetadata files, download IBM DataStax Enterprise **version 6.8.x** from [IBM Fix Central](https://www.ibm.com/support/fixcentral/options?selectionBean.selectedTab=find&selection=ibm%2fInformation+Management%3bibm%2fInformation+Management%2fIBM+DataStax+Enterprise) and use the `-d` flag with `build.sh` to automatically extract the required jars from the DSE tarball:
   ```bash
   ./build.sh -d /path/to/dse-6.8.x-bin.tar.gz
   ```
   
   **IMPORTANT:** Only DSE 6.8.x versions are supported. Only DSE 6.8.x has been tested; DSE 6.9 and later have not been verified.
   
   This will extract the required jars from the DSE tarball into `dse-stats-converter/.dse-libs/`:
   * agrona-*.jar
   * dse-commons-*.jar
   * dse-db-all-*.jar
   * durian-*.jar
   * jctools-core-*.jar
   * netty-all-*.jar
   * rxjava-2.*.jar
   
   If the dse-db-all file exists in that folder, it will automatically enable the option within the run.sh script to offer the option of converting the files.
7. When running for the first time, execute the `mkhugozip.sh` script in `montecristo/src/main/resources/`

## License and Copyright

All contents in, and contributions to, this repository are copyrighted and licensed as:

&copy; DataStax, Inc.

Licensed under the Apache License, Version 2.0 (the “License”); you may not use
this file except in compliance with the License. You may obtain a copy of the
License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software distributed
under the License is distributed on an “AS IS” BASIS, WITHOUT WARRANTIES OR
CONDITIONS OF ANY KIND, either express or implied. See the License for the
specific language governing permissions and limitations under the License.
