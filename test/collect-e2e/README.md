# End-to-end test of `montecristo collect`

This tests `montecristo collect` the way it is used: over SSH, against several nodes, with the nodes found from one seed.
The collection is then analysed (`metrics`, `discovery --offline`), and the results are checked against what the test put
into the cluster. Unit tests (`CollectorTest`, `DseCollectTest`) cover the collector with a fake shell. This test covers
what a fake shell cannot: real SSH, real `nodetool`/`sstablemetadata`/`dsetool` output, real file permissions, and the report.

## What it runs

| Script | Cluster | Checks |
|---|---|---|
| `run-test.sh [cassandra:4.1\|cassandra:5.0\|cassandra:3.11]` | 3 Apache Cassandra nodes, one data centre, replication factor 3 | collection of every node, schema, SSTable statistics, row counts, incremental repair detection, cross-node configuration comparison, schema agreement, no key values leak |
| `run-dse-test.sh` | 1 DSE 6.8.66 node with DSE Search | `dse.yaml`, SSTable statistics in DSE's own format, Search index config and the report's Solr checks, complete JMX metrics, version, row counts |

Each node is the official image (`cassandra:*`, `datastax/dse-server:6.8.66`) plus an SSH server and a user `ops` with a key
and passwordless `sudo`, like a production node an operator reaches over SSH (`Dockerfile.cassandra`, `Dockerfile.dse`).
The nodes have fixed addresses on a Docker network (`172.28.0.11`–`13`, DSE `172.28.0.21`) that the host reaches directly.

Test data (`seed-cassandra.cql`, `seed-dse.cql`): customer names such as `customer-42` are written as partition keys, so the
test can check that none of them end up in the collected files. On the Cassandra cluster, `shop.orders` is incrementally
repaired and `shop.customers` is not.

`run-test.sh`:
1. starts a fresh cluster (`docker compose down -v`, then `up --wait`; the nodes start one after the other);
2. loads the data, flushes it on every node, runs `nodetool repair shop orders` (incremental);
3. records the nodes' SSH host keys in `known_hosts` (`collect` runs `ssh` in batch mode, which refuses unknown host keys);
4. runs `montecristo collect out/cassandra-<version> --seed 172.28.0.11 --ssh-user ops --sudo` with the test key;
5. runs `montecristo metrics` and `montecristo discovery --offline` on the result;
6. checks the files and the report, prints PASS/FAIL per check, and exits non-zero when a check fails.

## Running it

Needs Docker with Compose, JDK 11 at `/usr/lib/jvm/java-11-openjdk-amd64` (or `JAVA11_HOME`), and montecristo built:

    (cd ../../montecristo && ./gradlew installDist)
    ./run-test.sh                  # Cassandra 4.1
    ./run-test.sh cassandra:5.0
    docker compose stop            # free the memory before DSE
    ./run-dse-test.sh

Memory: the Cassandra nodes have a 512 MB heap and a 1.2 GB container limit each (about 3.6 GB for the cluster), the DSE node
a 1 GB heap and 2.5 GB. On a small machine run one at a time. The clusters stay up after the test; `docker compose down -v`
and `docker compose --profile dse down -v` remove them. Results stay in `out/` (git-ignored), with the collection log, the
analysis log and the report of each run.

## Results

Run on 2026-12-15 on a 4-CPU, 6 GB Ubuntu 24.04 machine, Docker 29.1, JDK 11.0.33, from branch `unit8-dse-collect`.

| Cluster | Checks | Cluster start | `collect` (3 nodes in parallel) |
|---|---|---|---|
| Apache Cassandra 4.1.12, 3 nodes | **22 of 22 passed** | 201 s | 91 s |
| Apache Cassandra 5.0.9, 3 nodes | **22 of 22 passed** | 196 s | 92 s |
| DSE 6.8.66 with Search, 1 node | **11 of 11 passed** | 55 s | about 45 s |

What passing means, in the report: every node collected over SSH from one `--seed`; the three `cassandra.yaml` compared with no
mismatches; schema versions in agreement; row counts of 900 per table (300 rows × 3 replicas), including the repaired table;
the incremental repair of `shop.orders` detected; on DSE, the Solr checks of the search index, its row counts and its version.
No partition key value (`customer-…`) is in any collected SSTable statistics file.

`run.sh` was tested by hand on the same Cassandra 4.1.12 cluster (branch `unit9-run-collect`), with the default Java at 25,
from a directory outside the repository, with no input on stdin (so any question would have failed the run):

| Command | Result |
|---|---|
| `./run.sh collect -s live --seed 172.28.0.11 --ssh-user ops --sudo --ssh-option=-i --ssh-option=…` | collected 3 nodes, report built, exit 0 |
| `./run.sh -s c41` on an earlier collection | report built, no questions, no DSE jars needed, exit 0 |
| `./run.sh collect x` (no nodes given) | says to give `--seed`, `--hosts` or `--local` |
| `./run.sh collect y --seed 172.28.0.99` (no such host) | prints the SSH error, exit 1 |
| `./run.sh live` without Hugo installed | report built, prints how to serve it |

### Collection steps that fail in a container, and why that is expected

These fail on every node in every run. They are recorded in each node's `collection.log`, the rest of the collection goes on,
and the report says the information is missing. None is a collector fault:

| Step | Why it fails here | On a real node |
|---|---|---|
| `os/chronyc_sources`, `os/ntpq_p` | the images have no time service | collected when chrony or ntpd is installed |
| `os/limits.d/cassandra.conf` | the images have no such file | collected when present (package installs create it) |
| `os/env` | reading `/proc/<pid>/environ` of the Cassandra process needs `CAP_SYS_PTRACE`, which Docker does not give even to root | collected with `--sudo` |
| `os/ip_addr` (DSE only) | the DSE image has no `ip` command | collected where `iproute2` is installed |

### Bugs this test found, all fixed on this branch

1. **Incremental repair was never detected on Cassandra 4.0+, and repaired tables showed 0 rows.** Cassandra 4.x prints
   `Repaired at: 1797320052638 (12/15/2026 07:34:12)`; the parser could not read that as a number and dropped the SSTable.
   An analysis bug (upstream), not a collector one: it affects collections made with the DataStax collector too.
2. **Over SSH, `nodetool` could not find Java** when Java is not on the PATH of a non-interactive session (the Cassandra
   image; any install whose `JAVA_HOME` is set only for the service). Every nodetool step failed. `collect` now sets
   `JAVA_HOME`, when unset, to the Java that runs the node.
3. **The I/O scheduler of LVM / device-mapper data devices was never collected**, because such devices have none; it is now
   read from the disk under them. The same is true on the test machine itself, not only in containers.
4. **`--seed` said "No nodes found" when SSH failed** (here: an unknown host key). It now gives ssh's own message.
5. A regression in this branch, caught by the 5.0 run: the `JAVA_HOME` setting of fix 2 was put in front of each nodetool
   call, which made `tablestats || cfstats` always run `cfstats` too: doubled table statistics on 4.1, a failed step on 5.0
   (`cfstats` is gone). Now once per script; the check "table statistics once" guards it.

And on DSE (`run-dse-test.sh`):

6. SSTable statistics were not collected at all; DSE 6's `bti` format needs DSE's own reader. Now read on the node.
7. Search core configurations were not collected (the report's Solr checks were empty).
8. `dse.yaml` was not found in a tarball layout (`resources/dse/conf`), and the data directory was taken to be
   `/opt/dse/data`, which DSE sets but does not use.
9. On a Search node `sjk mxdump` stops half way (Tomcat's `WebappLoader` bean cannot be sent over JMX), which left no JMX
   metrics; the domains the analysis reads are now dumped one by one.
10. The report's hinted handoff section failed on DSE 6.8 (no hints pool in tpstats).

### Not covered

- Cassandra 3.11 and DSE 5.1 (Java 8 nodes; no `sjk mxdump`, so metrics come from tablestats). `run-test.sh cassandra:3.11`
  should work but has not been run.
- More than one data centre, and nodes with authentication (JMX `-u/-pw`, CQL passwords) or TLS.
- A DSE cluster of several nodes, and DSE Analytics or Graph workloads.
- Real hardware: the storage, NTP and limits sections see what a container shows.
