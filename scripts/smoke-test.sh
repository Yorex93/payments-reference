#!/usr/bin/env bash
# Starts the built image in every role against an empty Spanner emulator, as a release would.
# Build the image first: ./gradlew bootJar && docker build -t payments .
# With a second image, the first migrates and the second runs: the previous release on the new schema.
set -euo pipefail
migrating=${1:-payments}
image=${2:-$migrating}
emulator=gcr.io/cloud-spanner-emulator/emulator@sha256:c8e2ae8c8fe0bfd245651c8ed60f2f481263c59f338e393986f90c070eaae484
roles="api callbacks staff workers scheduler"
run=payments-smoke-$$
clean() {
  for name in spanner migrate $roles; do docker rm -f "$run-$name" >/dev/null 2>&1 || true; done
  docker network rm "$run" >/dev/null 2>&1 || true
}
trap clean EXIT
fail() {
  echo "FAILED after ${SECONDS}s: $1"
  for name in migrate $roles; do
    docker inspect "$run-$name" >/dev/null 2>&1 || continue
    echo "--- $name: $(docker inspect -f '{{.State.Status}}, exit code {{.State.ExitCode}}' "$run-$name")"
    docker logs "$run-$name" 2>&1 | tail -n 15 | cut -c1-600
  done
  exit 1
}
wait_for() { for _ in $(seq 60); do curl -sf -m 2 "$1" >/dev/null && return; sleep 0.5; done; curl -s -m 2 -w ' -> %{http_code}\n' "$1" || true; fail "$1 did not answer"; }
port() { docker port "$run-$1" "$2/tcp" | head -1 | sed 's/.*://'; }

docker network create "$run" >/dev/null
docker run -d --platform linux/amd64 --name "$run-spanner" --network "$run" -p 127.0.0.1::9020 "$emulator" >/dev/null
admin=http://localhost:$(port spanner 9020)/v1/projects/demo-project/instances
wait_for "$admin"
curl -sf -XPOST "$admin" -d '{"instanceId":"smoke","instance":{"config":"emulator-config","displayName":"smoke","nodeCount":1}}' >/dev/null
curl -sf -XPOST "$admin/smoke/databases" -d '{"createStatement":"CREATE DATABASE payments"}' >/dev/null
settings=(--network "$run" -e "PAYMENTS_SPANNER_EMULATOR_HOST=$run-spanner:9010" -e PAYMENTS_DEMO_ADAPTERS=true
  -e PAYMENTS_SPANNER_DATABASE=projects/demo-project/instances/smoke/databases/payments)

if docker run --rm "${settings[@]}" -e PAYMENTS_ROLE=api "$image" >/dev/null 2>&1; then fail "api started on an empty database"; fi
docker run --name "$run-migrate" "${settings[@]}" -e PAYMENTS_ROLE=migrate "$migrating" >/dev/null || fail "migrate"
for role in $roles; do
  docker run -d --name "$run-$role" -p 127.0.0.1::8080 "${settings[@]}" -e PAYMENTS_ROLE="$role" "$image" >/dev/null
  # One after another: five starting at once on a small machine take several times as long.
  wait_for "http://localhost:$(port "$role" 8080)/actuator/health/readiness"
  echo "$role is ready"
done

# What staff decide on one role reaches another through the database.
curl -sf -XPOST "http://localhost:$(port staff 8080)/staff/providers/demo-ng-nip-a/stop" \
  -H 'content-type: application/json' -d '{"actor":"smoke","reason":"SMOKE"}' >/dev/null
sleep 6
quote=$(curl -sf -XPOST "http://localhost:$(port api 8080)/api/transfers/prepare" -H 'content-type: application/json' -d '{"market":"NG",
  "callerId":"smoke","amountMinor":1000,"currency":"NGN","destinationType":"NigerianBankAccount","institutionId":"demo-ng-bank","identifier":"0001112223"}')
[[ $quote == *'"routeAvailable":false'* ]] || fail "the api role still uses a stopped provider: $quote"

docker stop -t 1 "$run-spanner" >/dev/null
status=$(curl -s -m 20 -o /dev/null -w '%{http_code}' "http://localhost:$(port api 8080)/actuator/health/readiness")
[[ $status == 503 ]] || fail "readiness without a database is $status"
echo "the image works"
