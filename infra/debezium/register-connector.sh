#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CONNECT_URL="${CONNECT_URL:-http://localhost:8083}"
CONNECTOR_CONFIG="${1:-${SCRIPT_DIR}/outbox-connector.json}"
CONNECTOR_NAME="$(python3 -c "import json, sys; print(json.load(open(sys.argv[1]))['name'])" "${CONNECTOR_CONFIG}")"

echo "Waiting for Kafka Connect at ${CONNECT_URL}..."
for i in $(seq 1 60); do
    if curl -sf "${CONNECT_URL}/connectors" >/dev/null 2>&1; then
        break
    fi
    if [[ "${i}" -eq 60 ]]; then
        echo "Kafka Connect did not become ready in time" >&2
        exit 1
    fi
    sleep 2
done

if curl -sf "${CONNECT_URL}/connectors/${CONNECTOR_NAME}" >/dev/null 2>&1; then
    echo "Updating existing connector ${CONNECTOR_NAME}..."
    python3 -c "import json, sys; print(json.dumps(json.load(open(sys.argv[1]))['config']))" "${CONNECTOR_CONFIG}" \
        | curl -sf -X PUT -H "Content-Type: application/json" --data-binary @- \
            "${CONNECT_URL}/connectors/${CONNECTOR_NAME}/config" >/dev/null
else
    echo "Creating connector ${CONNECTOR_NAME}..."
    curl -sf -X POST -H "Content-Type: application/json" --data-binary @"${CONNECTOR_CONFIG}" \
        "${CONNECT_URL}/connectors" >/dev/null
fi

echo "Waiting for ${CONNECTOR_NAME} RUNNING status..."
for i in $(seq 1 30); do
    STATUS_JSON="$(curl -sf "${CONNECT_URL}/connectors/${CONNECTOR_NAME}/status" || true)"
    if [[ -n "${STATUS_JSON}" ]] && python3 -c "
import json, sys
s = json.loads(sys.argv[1])
ok = s.get('connector', {}).get('state') == 'RUNNING' and any(t.get('state') == 'RUNNING' for t in s.get('tasks', []))
sys.exit(0 if ok else 1)
" "${STATUS_JSON}"; then
        echo "${STATUS_JSON}"
        exit 0
    fi
    sleep 1
done

echo "Connector did not reach RUNNING state:" >&2
curl -s "${CONNECT_URL}/connectors/${CONNECTOR_NAME}/status" >&2 || true
exit 1
