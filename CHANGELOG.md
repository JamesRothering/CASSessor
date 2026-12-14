# Changelog

This file lists what the CASSessor fork adds to [datastax-labs/Montecristo](https://github.com/datastax-labs/Montecristo)
(upstream state at the fork point: `48c70c6`). Upstream does not keep a changelog.

## CASSessor (unreleased)

### Adopted from upstream pull requests (commit authorship preserved)

- [#19](https://github.com/datastax-labs/Montecristo/pull/19): Java 11 and the dependency security fixes. The build and the tests need JDK 11.
  The montecristo build pins a Gradle JDK 11 toolchain, so that it also builds when Gradle is started with another JDK.
- [#22](https://github.com/datastax-labs/Montecristo/pull/22): dse-stats-converter fix, dependency upgrades, `build.sh -D / -O`. Conflicts with #19 resolved by taking the Java 11 versions of logback, Lucene and snakeyaml and the
  Cassandra 4.0.20 / netty / jackson / Gradle 8.5 upgrades of #22. Lucene 9 index files are not readable by older versions, delete any existing log index.
- [#23](https://github.com/datastax-labs/Montecristo/pull/23): no `read_repair_chance` checks on Cassandra 5.0+, other 5.0+ improvements.
- [#17](https://github.com/datastax-labs/Montecristo/pull/17): logback date formats in log files.
- [#20](https://github.com/datastax-labs/Montecristo/pull/20) (was a draft): parsing of units in cassandra.yaml, line numbers of settings. Completed:
  unset settings report the default of the database version (was a raw number taken as bytes, giving a wrong "throughput per compactor is too low");
  the value is displayed as written instead of as a number of bytes; lower case and bare `B/s` units, trailing text rejected; a repeated key has the line of its last occurrence.
- the `chrony-support` and `ip-addr-support` branches: chronyc sources for the NTP section and `ip -o addr show` parsing.

### Upstream issues fixed

- [#9](https://github.com/datastax-labs/Montecristo/issues/9): redacted passwords (`****`) in cassandra.yaml / dse.yaml no longer fail the run; other unparsable lines are skipped with a warning.
  Tests: `CassandraYamlParserTest.testRedactedPasswordsDoNotBreakParsing`, `testRedactedPasswordInDseYaml`, `testAnotherUnparsableLineIsSkippedAndTheRestIsKept`.
- [#11](https://github.com/datastax-labs/Montecristo/issues/11): `assertThat(x)` with no terminal assertion asserted nothing (14 statements in `RingParserTest` and `YamlConfigTest`); they now end in `isTrue()`.
  Bare `.isTrue` style terminals were turned into calls.
- [#16](https://github.com/datastax-labs/Montecristo/issues/16): every unit based setting of Cassandra 4.1 / 5.0 (durations, data storage, data rates) with its legacy name; `Cluster.getUnitSetting`.
  Streaming, memtable, cache and authentication sections use it. Tests: `UnitSettingsTest`.
- [#21](https://github.com/datastax-labs/Montecristo/issues/21): *Conflicting settings* section for a setting present under both its legacy and new name. Tests: `ConflictingSettingsSectionTest`.
- [#15](https://github.com/datastax-labs/Montecristo/issues/15): offline mode (`--offline`, `MONTECRISTO_OFFLINE`, `-Dmontecristo.offline`) with bundled release lists and base cassandra.yaml files; a failed fetch no longer aborts the run. Tests: `NetworkTest`.

### Collecting without the DataStax collector

- `montecristo collect`: collects the diagnostics straight from the nodes over SSH (system `ssh`, batch mode; `--hosts`, `--hosts-file` or
  `--seed` to find the nodes with nodetool status) or on the node itself (`--local`), into the layout the analysis reads. No S3 dead drop,
  no encryption step, nothing installed on the nodes, read only. Locations come from the running Cassandra process (package or tarball,
  relative paths resolved). Metrics with `nodetool sjk mxdump` (4.0+), so no JMX port has to be open to the network; schema with cqlsh.
  Secrets in yaml files, command lines and the environment are masked before they are written. A `collection.log` per node.
  Tests: `CollectorTest`. Checked end to end against Cassandra 4.1.12: collect, metrics, discovery.
- `run.sh` wrote the literal `BUCKET_ISSUE_FOLDER` into `issue.txt`.
- `mkhugozip.sh` falls back to Python when there is no `zip` command.

### Other fixes

- The GC is detected as CMS from `-XX:+UseConcMarkSweepGC` alone (Java 9+ has no ParNew; Cassandra 4.x on Java 11), and CMS without
  `-Xmn` no longer stops the run with a NullPointerException. Tests: `JvmSettingsParserTest.cmsOnJava11WithoutParNew`, `cmsWithoutXmnDoesNotFail`.
- Storage: the read ahead of a device with a dash in its name (`dm-0`, LVM / device mapper) was looked up as `dm` and not shown.
  Test: `ArtifactsTest.readAheadDeviceNamesKeepTheirDashes`.

- The compaction section reads `compaction_throughput` and the legacy `compaction_throughput_mb_per_sec` as MiB/s, as Cassandra does, through `Cluster.getUnitSetting`
  (was decimal megabytes, upstream #20 behaviour). `compaction_throughput: 16MiB/s` now gets the low default advice like `compaction_throughput_mb_per_sec: 16`, and `200MiB/s` is no longer
  "unusually high". Thresholds and advice are in MiB/s. Tests: `CompactionSettingsTest.getDocumentLegacyThroughputIsReadAsMebibytes`, `getDocumentTwoHundredMebibytesIsNotUnusuallyHigh`.
- CI builds with Java 11 (the CI part of upstream #19), with current `checkout` / `setup-java` actions.
