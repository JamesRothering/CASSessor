## Conflicting settings

From Cassandra 4.1, settings which take a value with units are named without the unit, for example `compaction_throughput: 64MiB/s` replaces `compaction_throughput_mb_per_sec: 64`. Cassandra accepts both names, and when a cassandra.yaml has both, **the one that is last in the file is used** (CASSANDRA-17379). The following settings appear under both names, so the value in effect may not be the one that was intended:

{{conflicts}}
