#!/bin/sh
set -eu
cd "$(dirname "$0")"
docker info >/dev/null 2>&1 || { echo "Ouvre Docker Desktop et attends Engine running."; exit 1; }
if [ ! -f .env ]; then
  key=$(openssl rand -hex 32)
  (umask 077; printf 'INTERNAL_KEY=%s\n' "$key" >.env)
fi
mvn -B -ntp clean verify
docker compose up --build --wait --wait-timeout 180
docker compose ps
curl -fsS http://127.0.0.1:8080/api/dentists -o /dev/null
echo "AK Dental prêt sur http://localhost:8080"
if [ "$(uname)" = Darwin ]; then open http://localhost:8080; fi
