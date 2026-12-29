#!/usr/bin/env bash
set -euo pipefail

# Generates 100% synthetic local CA, server keystore, client keystore, and truststore
# for verifying live X.509 mutual TLS (mTLS) callbacks under --spring.profiles.active=mtls.
# Output lives in ./certs (gitignored).

CERT_DIR="${1:-./certs}"
PASS="${SWITCH_TLS_KEYSTORE_PASSWORD:-synthetic-mtls-pass}"

mkdir -p "$CERT_DIR"

# 1. Synthetic Root CA
openssl req -x509 -newkey rsa:2048 -nodes \
  -keyout "$CERT_DIR/ca.key" \
  -out "$CERT_DIR/ca.crt" \
  -days 365 \
  -subj "/CN=synthetic-ca.switch-sandbox.local"

# 2. Switch Server Certificate (SAN: localhost, 127.0.0.1)
openssl req -newkey rsa:2048 -nodes \
  -keyout "$CERT_DIR/switch-server.key" \
  -out "$CERT_DIR/switch-server.csr" \
  -subj "/CN=localhost"

cat > "$CERT_DIR/server-ext.cnf" <<'EOF'
subjectAltName=DNS:localhost,IP:127.0.0.1
extendedKeyUsage=serverAuth
EOF

openssl x509 -req \
  -in "$CERT_DIR/switch-server.csr" \
  -CA "$CERT_DIR/ca.crt" -CAkey "$CERT_DIR/ca.key" -CAcreateserial \
  -out "$CERT_DIR/switch-server.crt" \
  -days 365 \
  -extfile "$CERT_DIR/server-ext.cnf"

openssl pkcs12 -export \
  -in "$CERT_DIR/switch-server.crt" \
  -inkey "$CERT_DIR/switch-server.key" \
  -certfile "$CERT_DIR/ca.crt" \
  -out "$CERT_DIR/switch-server.p12" \
  -name switch-server \
  -passout "pass:$PASS"

# 3. Synthetic Acquirer Client Certificate
openssl req -newkey rsa:2048 -nodes \
  -keyout "$CERT_DIR/acquirer-client.key" \
  -out "$CERT_DIR/acquirer-client.csr" \
  -subj "/CN=synthetic-acquirer.switch-sandbox.local"

cat > "$CERT_DIR/client-ext.cnf" <<'EOF'
extendedKeyUsage=clientAuth
EOF

openssl x509 -req \
  -in "$CERT_DIR/acquirer-client.csr" \
  -CA "$CERT_DIR/ca.crt" -CAkey "$CERT_DIR/ca.key" -CAcreateserial \
  -out "$CERT_DIR/acquirer-client.crt" \
  -days 365 \
  -extfile "$CERT_DIR/client-ext.cnf"

openssl pkcs12 -export \
  -in "$CERT_DIR/acquirer-client.crt" \
  -inkey "$CERT_DIR/acquirer-client.key" \
  -certfile "$CERT_DIR/ca.crt" \
  -out "$CERT_DIR/acquirer-client.p12" \
  -name synthetic-acquirer \
  -passout "pass:$PASS"

# 4. Server Truststore containing Synthetic CA
rm -f "$CERT_DIR/switch-truststore.p12"
keytool -importcert -noprompt -trustcacerts \
  -alias synthetic-ca \
  -file "$CERT_DIR/ca.crt" \
  -keystore "$CERT_DIR/switch-truststore.p12" \
  -storetype PKCS12 \
  -storepass "$PASS"

FP=$(openssl x509 -in "$CERT_DIR/acquirer-client.crt" -noout -fingerprint -sha256 | sed 's/://g' | awk -F= '{print "SHA256:" toupper($2)}')
echo "Generated synthetic mTLS material in $CERT_DIR"
echo "Client subject: CN=synthetic-acquirer.switch-sandbox.local"
echo "Client fingerprint: $FP"
