#!/bin/bash
# End-to-end test of `montecristo collect` against a 3-node Apache Cassandra cluster in Docker, over SSH.
# See README.md in this folder.
#
#   ./run-test.sh [cassandra:4.1 | cassandra:5.0 | cassandra:3.11]     (default cassandra:4.1)
#
# Starts a fresh cluster, loads test data, runs an incremental repair on one table, collects with --seed over SSH,
# runs the analysis (metrics, discovery --offline) and checks the results. Exits non-zero when a check fails.
# Leaves the cluster running (docker compose down -v to remove it) and the results in out/<version>/.
set -euo pipefail
cd "$(dirname "$0")"

IMAGE=${1:-cassandra:4.1}
VERSION=${IMAGE#cassandra:}
export CASSANDRA_IMAGE=$IMAGE CASSANDRA_TAG=$VERSION
export JAVA_HOME=${JAVA11_HOME:-/usr/lib/jvm/java-11-openjdk-amd64}
ROOT=$(cd ../.. && pwd)
M=$ROOT/montecristo/build/install/montecristo/bin/montecristo
OUT=$PWD/out/cassandra-$VERSION
NODES="172.28.0.11 172.28.0.12 172.28.0.13"
SSH_OPTIONS=(--ssh-option=-i --ssh-option="$PWD/id_ed25519" --ssh-option=-o --ssh-option="UserKnownHostsFile=$PWD/known_hosts")

failures=0
check() {  # check <description> <command...>
    local what=$1; shift
    if "$@"; then echo "PASS  $what"; else echo "FAIL  $what"; failures=$((failures + 1)); fi
}
log() { echo; echo "== $*"; }

[ -x "$M" ] || { echo "Build montecristo first: (cd $ROOT/montecristo && ./gradlew installDist)"; exit 2; }
[ -f id_ed25519 ] || ssh-keygen -q -t ed25519 -N '' -C cassessor-e2e -f id_ed25519

log "Fresh 3-node cluster on $IMAGE"
docker compose down -v --remove-orphans >/dev/null 2>&1 || true
docker compose build -q
start=$(date +%s)
docker compose up -d --wait
echo "cluster up in $(( $(date +%s) - start ))s"
docker compose exec -T cass1 nodetool status | grep -E '^[UD][NLJM] '

log "Test data: 300 customers and 300 orders, replicated 3 times; incremental repair of shop.orders"
docker compose cp seed-cassandra.cql cass1:/tmp/seed.cql >/dev/null
docker compose exec -T cass1 cqlsh 172.28.0.11 -f /tmp/seed.cql
for n in cass1 cass2 cass3; do docker compose exec -T $n nodetool flush shop; done
# incremental is the default of nodetool repair from Cassandra 2.2; 3.11 needs a primary range or full for a keyspace subset
docker compose exec -T cass1 nodetool repair shop orders | tail -1

log "SSH host keys"
touch known_hosts
for h in $NODES; do ssh-keygen -R "$h" -f known_hosts >/dev/null 2>&1 || true; ssh-keyscan -t ed25519 "$h" 2>/dev/null >> known_hosts; done

log "collect --seed 172.28.0.11 over SSH as ops, with --sudo"
rm -rf "$OUT"
start=$(date +%s)
"$M" collect "$OUT" --seed 172.28.0.11 --ssh-user ops --sudo "${SSH_OPTIONS[@]}" 2>&1 | grep -v '^SLF4J' | tee "$OUT.collect.log"
echo "collected in $(( $(date +%s) - start ))s"

log "Analysis: metrics, discovery --offline"
echo "e2e-cassandra-$VERSION" > "$OUT/issue.txt"
(cd "$ROOT/montecristo" && "$M" metrics "$OUT" --overwrite && "$M" discovery --offline -e executionProfile.yaml "$OUT") > "$OUT/analysis.log" 2>&1
REPORT=$OUT/reports/montecristo/content

log "Checks"
check "3 nodes collected" test "$(ls "$OUT/extracted" | wc -l)" -eq 3
check "schema collected" grep -q "CREATE TABLE shop.orders" "$OUT/schema.cql"
for n in cass1 cass2 cass3; do
    check "$n: cassandra.yaml, nodetool status, tablestats" test -s "$OUT/extracted/$n/conf/cassandra.yaml" -a -s "$OUT/extracted/$n/nodetool/status" -a -s "$OUT/extracted/$n/nodetool/cfstats"
    check "$n: table statistics once (tablestats, not also cfstats)" test "$(grep -c '^Keyspace *: shop$' "$OUT/extracted/$n/nodetool/cfstats")" -eq 1
    check "$n: sstable statistics read on the node" grep -q "^OK   sstable-statistics/  [0-9]* sstables" "$OUT/extracted/$n/collection.log"
    check "$n: data device found" test -s "$OUT/extracted/$n/os-metrics/disk_device.txt"
done
check "no partition key values in the sstable statistics" sh -c "! grep -rq 'customer-' '$OUT'/extracted/*/sstable-statistics"
check "analysis finished" grep -q "Analysis terminated" "$OUT/analysis.log"
check "no report section failed" sh -c "! grep -q '^Error generating' '$OUT/analysis.log'"
check "row counts: shop.customers 900 (300 x 3 replicas)" grep -qE '^shop\.customers\|.*\|900\|[^|]*$' "$REPORT/070_astra_operations.md"
check "row counts: shop.orders 900 (repaired table)" grep -qE '^shop\.orders\|.*\|900\|[^|]*$' "$REPORT/070_astra_operations.md"
check "incremental repair detected" grep -q "### Incremental Repair" "$REPORT"/*operations*repair*.md
check "3 cassandra.yaml compared, no mismatches" grep -q "There are no configuration mismatches" "$REPORT/014_configuration_configuration_mismatches.md"
check "schema versions agree" grep -q "The schema versions are all in agreement" "$REPORT/034_data_model_schema_agreement.md"

echo
grep -h '^FAIL' "$OUT"/extracted/*/collection.log | sed 's/^FAIL /  /' | sort | uniq -c | sed 's/^/collection step failed on N nodes: /' || true
echo
if [ "$failures" -eq 0 ]; then echo "ALL CHECKS PASSED ($IMAGE)"; else echo "$failures CHECKS FAILED ($IMAGE)"; exit 1; fi
