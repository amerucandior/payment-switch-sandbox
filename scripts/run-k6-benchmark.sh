#!/usr/bin/env bash
set -euo pipefail

# Runs the containerized grafana/k6 load benchmark against a running Payment Switch Sandbox instance.
# Works with either docker or podman (no local k6 binary install required).

RUNTIME="${CONTAINER_RUNTIME:-$(command -v docker || command -v podman)}"
TARGET_URL="${TARGET_URL:-http://127.0.0.1:8080}"
TARGET_RPS="${TARGET_RPS:-100}"
DURATION="${DURATION:-30s}"
RUN_ID="${RUN_ID:-$(date +%s)}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "Running grafana/k6 benchmark: TARGET_URL=${TARGET_URL} TARGET_RPS=${TARGET_RPS} DURATION=${DURATION}"
"$RUNTIME" run --rm --network host \
  -e TARGET_URL="$TARGET_URL" \
  -e TARGET_RPS="$TARGET_RPS" \
  -e DURATION="$DURATION" \
  -e RUN_ID="$RUN_ID" \
  -v "${SCRIPT_DIR}/k6:/scripts:ro,Z" \
  docker.io/grafana/k6:0.56.0 run \
  --summary-trend-stats="avg,min,med,p(90),p(95),p(99),max" \
  /scripts/payment-load.js
