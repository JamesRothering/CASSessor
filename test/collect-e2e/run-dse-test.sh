#!/bin/bash
# End-to-end test of `montecristo collect` against a DSE 6.8 node with DSE Search, in Docker, over SSH. See README.md.
#
#   ./run-dse-test.sh
#
# Needs about 2.5 GB of free memory: stop the Cassandra cluster first (docker compose stop).
# Leaves the node running (docker compose --profile dse down -v to remove it) and the results in out/dse-6.8/.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME=${JAVA11_HOME:-/usr/lib/jvm/java-11-openjdk-amd64}
ROOT=$(cd ../.. && pwd)
M=$ROOT/montecristo/build/install/montecristo/bin/montecristo
OUT=$PWD/out/dse-6.8
NODE=172.28.0.21
SSH_OPTIONS=(--ssh-option=-i --ssh-option="$PWD/id_ed25519" --ssh-option=-o --ssh-option="UserKnownHostsFile=$PWD/known_hosts")

failures=0
check() {
    local what=$1; shift
    if "$@"; then echo "PASS  $what"; else echo "FAIL  $what"; failures=$((failures + 1)); fi
}
log() { echo; echo "== $*"; }

[ -x "$M" ] || { echo "Build montecristo first: (cd $ROOT/montecristo && ./gradlew installDist)"; exit 2; }
[ -f id_ed25519 ] || ssh-keygen -q -t ed25519 -N '' -C cassessor-e2e -f id_ed25519

log "Fresh DSE 6.8.66 node with Search"
docker compose --profile dse rm -sfv dse1 >/dev/null 2>&1 || true
docker compose --profile dse build -q dse1
start=$(date +%s)
docker compose --profile dse up -d --wait dse1
echo "node up in $(( $(date +%s) - start ))s"

log "Test data: shop.products with a search index, shop.orders"
docker compose --profile dse cp seed-dse.cql dse1:/tmp/seed.cql >/dev/null
docker compose --profile dse exec -T dse1 cqlsh -f /tmp/seed.cql
docker compose --profile dse exec -T dse1 nodetool flush shop

touch known_hosts
ssh-keygen -R "$NODE" -f known_hosts >/dev/null 2>&1 || true
ssh-keyscan -t ed25519 "$NODE" 2>/dev/null >> known_hosts

log "collect --seed $NODE over SSH as ops, with --sudo"
rm -rf "$OUT"
"$M" collect "$OUT" --seed "$NODE" --ssh-user ops --sudo "${SSH_OPTIONS[@]}" 2>&1 | grep -v '^SLF4J' | tee "$OUT.collect.log"

log "Analysis: metrics, discovery --offline"
echo "e2e-dse-6.8" > "$OUT/issue.txt"
(cd "$ROOT/montecristo" && "$M" metrics "$OUT" --overwrite && "$M" discovery --offline -e executionProfile.yaml "$OUT") > "$OUT/analysis.log" 2>&1
REPORT=$OUT/reports/montecristo/content
N=$OUT/extracted/dse1

log "Checks"
check "dse.yaml collected (tarball layout: resources/dse/conf)" test -s "$N/conf/dse.yaml"
check "sstable statistics read with DSE's own sstablemetadata (bti format, no DSE jars here)" grep -q "^OK   sstable-statistics/  [0-9]* sstables" "$N/collection.log"
check "no partition key values in the sstable statistics" sh -c "! grep -rq 'customer-' '$N/sstable-statistics'"
check "search core config collected" grep -q "<config>" "$N/solr/shop.products/solrconfig.xml"
check "JMX metrics complete despite DSE Search's Tomcat bean" grep -q "^OK   jmx_dump.json" "$N/collection.log"
check "data device found" test -s "$N/os-metrics/disk_device.txt"
check "analysis finished" grep -q "Analysis terminated" "$OUT/analysis.log"
check "no report section failed" sh -c "! grep -q '^Error generating' '$OUT/analysis.log'"
check "report: DSE 6.8.66" grep -q "The version of DSE currently in use is 6.8.66" "$REPORT/012_configuration_cassandra_version.md"
check "report: Solr checks of the search index" grep -q "^Solr - Merge Factor||Fail|1 search indexes" "$REPORT/069_astra_guardrails.md"
check "report: row counts shop.products 2, shop.orders 1" sh -c "grep -qE '^shop\.products\|.*\|2\|[^|]*$' '$REPORT/070_astra_operations.md' && grep -qE '^shop\.orders\|.*\|1\|[^|]*$' '$REPORT/070_astra_operations.md'"

echo
grep -h '^FAIL' "$N/collection.log" | sed 's/^FAIL /collection step failed: /' || true
echo
if [ "$failures" -eq 0 ]; then echo "ALL CHECKS PASSED (DSE 6.8.66)"; else echo "$failures CHECKS FAILED (DSE 6.8.66)"; exit 1; fi
