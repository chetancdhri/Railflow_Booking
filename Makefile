.PHONY: build test keys up down logs smoke k8s-keys k8s-railradar k8s-local clean

build:            ## Compile, test and package all services
	mvn -B -DskipTests package

test:             ## Unit + Testcontainers integration tests (needs Docker)
	mvn -B verify

keys:             ## Create a persistent RS256 dev signing key in .env (git-ignored) for docker compose
	@grep -q '^JWT_PRIVATE_KEY=' .env 2>/dev/null || { \
	  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null \
	  | awk 'BEGIN{ORS="\\n"} {print}' | sed "s/^/JWT_PRIVATE_KEY='/; s/$$/'/" >> .env; echo >> .env; \
	  echo "Generated JWT signing key in .env"; }

up: build keys    ## Build images and start the whole platform locally
	docker compose up -d --build
	@echo "Gateway http://localhost:8080 | Admin http://localhost:3000 | Mail http://localhost:8025"

down:
	docker compose down

logs:
	docker compose logs -f --tail=100

smoke:            ## End-to-end booking -> payment -> confirm -> cancel -> refund
	./scripts/e2e-smoke.sh

k8s-keys:         ## Generate the auth-service signing key for the local k8s overlay (git-ignored)
	@test -f infra/k8s/overlays/local/jwt-private.pem || \
	  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out infra/k8s/overlays/local/jwt-private.pem

k8s-railradar:    ## Store RAILRADAR_API_KEY (from your shell) as a secret only train-service mounts
	@test -n "$$RAILRADAR_API_KEY" || (echo "export RAILRADAR_API_KEY first" && exit 1)
	kubectl create secret generic railflow-railradar --from-literal=RAILRADAR_API_KEY="$$RAILRADAR_API_KEY" \
	  --dry-run=client -o yaml | kubectl apply -f -

k8s-local: k8s-keys ## Deploy to kind/minikube (images must be loaded into the cluster)
	kubectl apply -k infra/k8s/overlays/local

clean:
	mvn -q clean; docker compose down -v
