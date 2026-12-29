#!/usr/bin/env bash
set -euo pipefail

# Demonstrates live X.509 mutual TLS (mTLS) + HMAC-SHA256 callback handshake
# against Payment Switch Sandbox running with --spring.profiles.active=mtls on port 8443.

CERT_DIR="${1:-./certs}"
BASE_URL="${BASE_URL:-https://localhost:8443}"
HMAC_SECRET="${SWITCH_CALLBACK_HMAC_SECRET:-synthetic-dev-hmac-secret-do-not-use-in-prod-0123456789abcdef}"
TRANSFER_ID="${2:?Usage: $0 <cert-dir> <forwarded-transfer-uuid>}"

NOW=$(date +%s)
NONCE="mtls-demo-nonce-${NOW}-$$"
EVENT_ID="mtls-demo-evt-${NOW}-$$"
BODY="{\"providerEventId\":\"${EVENT_ID}\",\"transferId\":\"${TRANSFER_ID}\",\"outcome\":\"SETTLED\",\"amountMinor\":125000,\"currency\":\"KES\",\"acquirerReference\":\"SYNTH-MTLS-01\"}"

SIG=$(printf '%s.%s.%s' "$NOW" "$NONCE" "$BODY" \
  | openssl dgst -sha256 -hmac "$HMAC_SECRET" -hex \
  | awk '{print $NF}')

echo "1) Verifying TLS handshake rejects callback WITHOUT client certificate..."
if curl -sS --max-time 5 --cacert "$CERT_DIR/ca.crt" \
  -X POST "${BASE_URL}/v1/callbacks/acquirer" \
  -H "Content-Type: application/json" \
  -d "$BODY" >/dev/null 2>&1; then
  echo "ERROR: Expected TLS handshake rejection without client certificate" >&2
  exit 1
else
  echo "PASS: Connection without client certificate rejected at TLS handshake."
fi

echo "2) Sending callback WITH synthetic X.509 client certificate + valid HMAC-SHA256..."
curl -sS --fail-with-body \
  --cacert "$CERT_DIR/ca.crt" \
  --cert "$CERT_DIR/acquirer-client.crt" \
  --key "$CERT_DIR/acquirer-client.key" \
  -X POST "${BASE_URL}/v1/callbacks/acquirer" \
  -H "Content-Type: application/json" \
  -H "X-Timestamp: ${NOW}" \
  -H "X-Nonce: ${NONCE}" \
  -H "X-Signature: ${SIG}" \
  -d "$BODY"
echo ""
