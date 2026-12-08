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
# Results may include real trains from the RailRadar timetable (runId null until opened): take a RailFlow run.
RUN=$(curl -sf "$GW/api/trains/search?from=NDLS&to=BCT&date=$DATE" | tee /dev/stderr | j '[.[] | select(.runId != null)][0].runId')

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

# ------------------------------------------------------------------------------------------ security hardening
step "RS256 tokens verified against the public JWKS"
curl -sf "$GW/.well-known/jwks.json" | jq -c '.keys[] | {kty, alg, kid: (.kid[0:12] + "…"), hasPrivatePart: has("d")}'
echo "$TOKEN" | cut -d. -f1 | tr '_-' '/+' | base64 -d 2>/dev/null | jq -c . || true
FORGED="$(echo "$TOKEN" | cut -d. -f1).$(printf '{"sub":"%s","iss":"railflow","roles":["USER","ADMIN"],"exp":9999999999}' "$(uuidgen 2>/dev/null || cat /proc/sys/kernel/random/uuid)" | base64 -w0 | tr '+/' '-_' | tr -d '=').$(echo "$TOKEN" | cut -d. -f3)"
code=$(curl -s -o /dev/null -w "%{http_code}" "$GW/api/admin/analytics/summary" -H "Authorization: Bearer $FORGED")
echo "self-promoted ADMIN token (payload swapped, signature reused) -> HTTP $code"; [[ "$code" == 401 ]]

step "Brute-force lockout: 5 bad passwords lock the account, even the right password is refused"
for i in 1 2 3 4 5; do
  curl -s -o /dev/null -w "attempt $i -> HTTP %{http_code}\n" -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$EMAIL\",\"password\":\"wrong-$i-x\"}"
done
code=$(curl -s -o /dev/null -w "%{http_code}" -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' -d "{\"email\":\"$EMAIL\",\"password\":\"Passw0rd!\"}")
echo "correct password while locked -> HTTP $code"; [[ "$code" == 423 ]]
VICTIM=$(curl -sf "$GW/api/auth/admin/audit?email=$EMAIL&size=20" -H "Authorization: Bearer $ADMIN")
echo "$VICTIM" | jq -r '.[] | "  \(.at)  \(.event)  ip=\(.ip)"' | head -9
UID_=$(echo "$VICTIM" | j '.[0].userId')
curl -sf -X POST "$GW/api/auth/admin/users/$UID_/unlock" -H "Authorization: Bearer $ADMIN"
TOKEN=$(curl -sf -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' -d "{\"email\":\"$EMAIL\",\"password\":\"Passw0rd!\"}" | j .accessToken)
echo "admin unlocked the account; login works again ✔"

# ------------------------------------------------------------------------------------------------ waitlist & RAC
step "Waitlist & RAC on a small test train (1 x AC2 coach of 12 berths: 10 confirmed + 2 RAC berths = 4 RAC slots)"
TNO="9$(printf '%04d' $((RANDOM % 10000)))"
TID=$(curl -sf -X POST "$GW/api/trains" -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' -d '{
  "number":"'$TNO'","name":"Smoke Test Express","trainType":"EXPRESS","departureTime":"22:00",
  "coaches":[{"coachCode":"A1","coachType":"AC2","seatCount":12}],
  "stops":[{"stationCode":"NDLS","departureOffsetMin":0,"distanceKm":0},{"stationCode":"KOTA","arrivalOffsetMin":300,"distanceKm":465}]}' | j .id)
WRUN=$(curl -sf -X POST "$GW/api/trains/$TID/runs" -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d "{\"fromDate\":\"$DATE\",\"toDate\":\"$DATE\"}" | j '.[0].runId')
echo "train $TNO run $WRUN"

book_and_pay() { # token pax allowWaitlist -> booking id
  local pax="" i
  for i in $(seq 1 "$2"); do pax+="{\"name\":\"P$i\",\"age\":$((20+i)),\"gender\":\"M\"},"; done
  local b; b=$(curl -sf -X POST "$GW/api/bookings" -H "Authorization: Bearer $1" -H "Idempotency-Key: $(cat /proc/sys/kernel/random/uuid)" \
    -H 'Content-Type: application/json' -d "{\"trainRunId\":$WRUN,\"fromStation\":\"NDLS\",\"toStation\":\"KOTA\",\"coachType\":\"AC2\",\"passengers\":[${pax%,}],\"allowWaitlist\":$3}")
  local id; id=$(echo "$b" | j .id)
  for _ in $(seq 1 20); do
    [[ "$(curl -s -X POST "$GW/api/payments/$id/simulate" -H "Authorization: Bearer $1" | j .status)" == SUCCEEDED ]] && break; sleep 1
  done
  wait_for "$GW/api/bookings/$id" .status CONFIRMED "$1" >/dev/null
  echo "$id"
}
SOLO=$(book_and_pay "$TOKEN" 1 false); book_and_pay "$TOKEN" 5 false >/dev/null; book_and_pay "$TOKEN" 4 false >/dev/null
echo "10/10 confirmed berths sold"
curl -sf "$GW/api/availability/runs/$WRUN?from=NDLS&to=KOTA" | jq -c '.classes[] | {coachType, available, racAvailable, waitlisted, status}'
code=$(curl -s -o /dev/null -w "%{http_code}" -X POST "$GW/api/bookings" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(cat /proc/sys/kernel/random/uuid)" \
  -H 'Content-Type: application/json' -d "{\"trainRunId\":$WRUN,\"fromStation\":\"NDLS\",\"toStation\":\"KOTA\",\"coachType\":\"AC2\",\"passengers\":[{\"name\":\"X\",\"age\":30,\"gender\":\"F\"}],\"allowWaitlist\":false}")
echo "full class without waitlist opt-in -> HTTP $code"; [[ "$code" == 409 ]]
RAC=$(book_and_pay "$TOKEN" 4 true)
WL=$(book_and_pay "$TOKEN" 1 true)
curl -sf "$GW/api/bookings/$RAC" -H "Authorization: Bearer $TOKEN" | jq -c '{pnr, passengers: [.passengers[] | .currentStatus]}'
curl -sf "$GW/api/bookings/$WL" -H "Authorization: Bearer $TOKEN" | jq -c '{pnr, passengers: [.passengers[] | .currentStatus]}'
curl -sf "$GW/api/availability/runs/$WRUN?from=NDLS&to=KOTA" | jq -c '.classes[] | {coachType, available, racAvailable, waitlisted, status}'

step "A confirmed passenger cancels -> RAC 1 is confirmed, WL 1 moves up to RAC (automatic promotion)"
curl -sf -X POST "$GW/api/bookings/$SOLO/cancel" -H "Authorization: Bearer $TOKEN" | jq -c '{status, refundAmount}'
wait_for "$GW/api/bookings/$WL" '.passengers[0].status' RAC "$TOKEN" >/dev/null
curl -sf "$GW/api/bookings/$RAC" -H "Authorization: Bearer $TOKEN" | jq -c '{pnr, passengers: [.passengers[] | "\(.bookingStatus) -> \(.currentStatus)"]}'
curl -sf "$GW/api/bookings/$WL" -H "Authorization: Bearer $TOKEN" | jq -c '{pnr, passengers: [.passengers[] | "\(.bookingStatus) -> \(.currentStatus)"]}'
[[ "$(curl -sf "$GW/api/bookings/$RAC" -H "Authorization: Bearer $TOKEN" | j '.passengers[0].status')" == CNF ]]
sleep 2
curl -sf "$GW/api/notifications?size=3" -H "Authorization: Bearer $TOKEN" | jq -r '.content[] | "- \(.subject)"'

printf '\n\033[1;32mE2E smoke test passed\033[0m\n'
