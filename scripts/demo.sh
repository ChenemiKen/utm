#!/usr/bin/env bash
# Phase 2 smoke test: two USS nodes compete for the same airspace.
# Requires GNU date (Linux/WSL; on macOS install coreutils and use gdate).
#   1. docker compose up -d
#   2. mvn -q -DskipTests package
#   3. java -jar discovery-service/target/discovery-service-0.1.0-SNAPSHOT.jar
#   4. java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --utm.weather.mode=stub
#   5. java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --server.port=8083 --utm.uss.id=uss-b --utm.weather.mode=stub
set -euo pipefail

A=${USS_A:-http://localhost:8082}
B=${USS_B:-http://localhost:8083}
START=$(date -u -d '+30 minutes' +%Y-%m-%dT%H:%M:00Z)
END=$(date -u -d '+40 minutes' +%Y-%m-%dT%H:%M:00Z)

plan() {
  cat <<JSON
{"droneId":"$1","volume":{
  "footprint":[{"lat":51.5000,"lon":-0.1200},{"lat":51.5000,"lon":-0.1185},
               {"lat":51.5009,"lon":-0.1185},{"lat":51.5009,"lon":-0.1200}],
  "altMinM":50,"altMaxM":100,"timeStart":"$START","timeEnd":"$END"}}
JSON
}

post() { curl -s -w '\n-> HTTP %{http_code}\n' -H 'Content-Type: application/json' -d "$(plan "$2")" "$1/v1/operations"; }

echo "== uss-a requests the volume (expect 201 ACCEPTED)"
post "$A" drone-a1
echo
echo "== uss-b requests the same volume (expect 409 ALTERNATIVE_OFFERED with a later slot)"
post "$B" drone-b1
