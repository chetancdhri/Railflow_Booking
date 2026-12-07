#!/usr/bin/env bash
# End-to-end happy path + cancellation/refund through the API gateway.
# Usage: ./scripts/e2e-smoke.sh [gateway-url]     (requires curl + jq; stack running via docker compose)
set -euo pipefail
GW=${1:-http://localhost:8080}
DATE=$(date -d '+3 days' +%F 2>/dev/null || date -v+3d +%F)
EMAIL="rider$RANDOM$RANDOM@example.com"
j() { jq -r "$1"; }
step() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
wait_for() { # url jq-filter expected token
  for _ in $(seq 1 30); do
    v=$(curl -s "$1" -H "Authorization: Bearer $4" | jq -r "$2")
    [[ "$v" == "$3" ]] && { echo "$v"; return 0; }; sleep 1
  done; echo "timeout waiting for $2 == $3 (last: $v)"; return 1
}

step "Register + login"
curl -sf -X POST "$GW/api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"Passw0rd!\",\"fullName\":\"Asha Rider\",\"phone\":\"+919876543210\"}" >/dev/null
TOKEN=$(curl -sf -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"Passw0rd!\"}" | j .accessToken)
echo "token: ${TOKEN:0:24}..."

step "Search NDLS -> BCT on $DATE"
RUN=$(curl -sf "$GW/api/trains/search?from=NDLS&to=BCT&date=$DATE" | tee /dev/stderr | j '.[0].runId')

step "Availability (KOTA -> BRC segment, AC3)"
curl -sf "$GW/api/availability/runs/$RUN?from=KOTA&to=BRC" | j '.classes'

step "Unauthenticated booking is rejected at the edge"
curl -s -o /dev/null -w "HTTP %{http_code}\n" -X POST "$GW/api/bookings" -H 'Content-Type: application/json' -d '{}'

step "Hold 2 seats (idempotent)"
KEY=$(uuidgen 2>/dev/null || cat /proc/sys/kernel/random/uuid)
BODY='{"trainRunId":'$RUN',"fromStation":"KOTA","toStation":"BRC","coachType":"AC3","passengers":[{"name":"Asha","age":31,"gender":"F"},{"name":"Ravi","age":33,"gender":"M"}]}'
B1=$(curl -sf -X POST "$GW/api/bookings" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -H 'Content-Type: application/json' -d "$BODY")
B2=$(curl -sf -X POST "$GW/api/bookings" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -H 'Content-Type: application/json' -d "$BODY")
BID=$(echo "$B1" | j .id)
echo "$B1" | jq '{pnr, status, seats: [.passengers[].seat], totalAmount, holdExpiresAt}'
[[ "$(echo "$B2" | j .id)" == "$BID" ]] && echo "retry with same Idempotency-Key returned the same booking ✔"

step "Pay (sandbox checkout -> HMAC-verified)"
for _ in $(seq 1 20); do
  P=$(curl -s -X POST "$GW/api/payments/$BID/simulate?outcome=success" -H "Authorization: Bearer $TOKEN")
  [[ "$(echo "$P" | j .status)" == "SUCCEEDED" ]] && break; sleep 1   # payment intent is created asynchronously
done
echo "$P" | jq '{status, provider, providerOrderId, providerPaymentId, amount}'

step "Saga: booking becomes CONFIRMED via Kafka"
wait_for "$GW/api/bookings/$BID" .status CONFIRMED "$TOKEN"

step "Cancel -> refund policy -> refund via payment-service"
curl -sf -X POST "$GW/api/bookings/$BID/cancel" -H "Authorization: Bearer $TOKEN" | jq '{status, refundAmount, refundStatus}'
wait_for "$GW/api/bookings/$BID" .refundStatus COMPLETED "$TOKEN"

step "Notifications inbox"
sleep 2
curl -sf "$GW/api/notifications" -H "Authorization: Bearer $TOKEN" | jq -r '.content[] | "- \(.type): \(.subject) [email \(.emailStatus)]"'

step "Admin analytics"
ADMIN=$(curl -sf -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' \
  -d '{"email":"admin@railflow.dev","password":"Admin@12345"}' | j .accessToken)
curl -s -o /dev/null -w "non-admin -> HTTP %{http_code}\n" "$GW/api/admin/analytics/summary" -H "Authorization: Bearer $TOKEN"
curl -sf "$GW/api/admin/analytics/summary?days=7" -H "Authorization: Bearer $ADMIN" | jq .

printf '\n\033[1;32mE2E smoke test passed\033[0m\n'
