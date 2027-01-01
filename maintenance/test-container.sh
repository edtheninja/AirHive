#!/usr/bin/env bash
# Unique, internal-only network. No host ports, production URLs or shared volumes.
set -euo pipefail
umask 077
cpu=${TEST_CPUS:-0.1}
case "$cpu" in 0.1|0.5) ;; *) exit 2 ;; esac
tmp=$(mktemp -d)
id="airhive-test-$(openssl rand -hex 8)"
image="airhive-test:$id"
cleanup() {
  for service in app bridge source recovery vault cache; do
    docker rm -fv "$id-$service" >/dev/null 2>&1 || true
  done
  docker network rm "$id" >/dev/null 2>&1 || true
  docker image rm "$image" >/dev/null 2>&1 || true
  rm -rf -- "$tmp"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
mkdir "$tmp/context" "$tmp/fixtures"
cp maintenance/{Dockerfile,RedisPreflight.java,compile-preflight.sh,runner.py,database.py,requirements.txt,entrypoint.sh} "$tmp/context"
cp backend/target/backend-0.0.1-SNAPSHOT.jar "$tmp/context/app.jar"
# Test-only TCP bridges preserve the unmodified JAR's loopback validation.
cat >> "$tmp/context/Dockerfile" <<'BUILD'
USER root
RUN apt-get update && apt-get install -y --no-install-recommends socat && rm -rf /var/lib/apt/lists/*
USER postgres
BUILD
cp maintenance/{rehearse.py,rehearse.sh} "$tmp/fixtures"
chmod -R a+rX "$tmp/fixtures"
docker build -q -t "$image" "$tmp/context"
docker network create --internal "$id" >/dev/null
export POSTGRES_PASSWORD=$(openssl rand -hex 24)
export WORKER_PASSWORD=$(openssl rand -hex 24)
export VERIFIER_PASSWORD=$(openssl rand -hex 24)
export OPERATOR_PASSWORD=$(openssl rand -hex 24)
for service in source recovery vault; do
  db=$service
  if [[ $service == recovery ]]; then db=restore; fi
  docker run -d --name "$id-$service" --network "$id" --network-alias "$service" \
    -e POSTGRES_PASSWORD -e POSTGRES_DB="airhive_demo_$db" postgres:18-alpine >/dev/null
done
docker run -d --name "$id-cache" --network "$id" --network-alias cache redis:8-alpine >/dev/null
for service in source recovery vault; do
  for attempt in {1..60}; do
    if docker exec "$id-$service" pg_isready -h 127.0.0.1 -U postgres -q; then break; fi
    sleep 1
  done
  docker exec "$id-$service" pg_isready -h 127.0.0.1 -U postgres
done
{
  printf "CREATE ROLE worker LOGIN PASSWORD '%s';\nCREATE ROLE approver LOGIN PASSWORD '%s';\n" "$WORKER_PASSWORD" "$OPERATOR_PASSWORD"
  printf "CREATE ROLE verifier LOGIN PASSWORD '%s';\n" "$VERIFIER_PASSWORD"
  # Only the local fixture omits the Neon installation guard.
  sed -n '/^CREATE SCHEMA/,$p' maintenance/vault.sql | sed '/^COMMIT/d'
} | docker exec -i "$id-vault" psql -Xq -v ON_ERROR_STOP=1 -v worker=worker -v operator=approver -v verifier=verifier -U postgres airhive_demo_vault
# Keep the test-only proxies out of the application cgroup. Share only
# their internal network namespace, never the host network or process IDs.
docker run -d --name "$id-bridge" --network "$id" --entrypoint bash "$image" -ec '
  for pair in 5432:source 5433:recovery 5434:vault 6379:cache; do
    remote=5432
    if [[ $pair == 6379:* ]]; then remote=6379; fi
    socat "TCP4-LISTEN:${pair%:*},bind=127.0.0.1,fork,reuseaddr" "TCP4:${pair#*:}:$remote" &
  done
  wait -n' >/dev/null
echo "Application budget $cpu CPU, 512 MiB"
docker run --name "$id-app" --network "container:$id-bridge" --memory=512m --memory-swap=512m --cpus="$cpu" \
  -e POSTGRES_PASSWORD -e WORKER_PASSWORD -e OPERATOR_PASSWORD -e VERIFIER_PASSWORD \
  -v "$tmp/fixtures:/fixtures:ro" --entrypoint bash "$image" -ec '
    cd "$(mktemp -d)"
    mkdir -p backend/target maintenance
    cp /fixtures/* maintenance/
    ln -s /app/app.jar backend/target/backend-0.0.1-SNAPSHOT.jar
    for f in runner.py database.py entrypoint.sh; do ln -s "/app/$f" maintenance/; done
    ln -s /app/preflight backend/target/preflight
    export HOME=/tmp
    trap "cat /sys/fs/cgroup/memory.peak /sys/fs/cgroup/memory.events /sys/fs/cgroup/cpu.stat" EXIT
    bash maintenance/rehearse.sh container'
