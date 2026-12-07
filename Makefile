.PHONY: build test up down logs smoke k8s-local clean

build:            ## Compile, test and package all services
	mvn -B -DskipTests package

test:             ## Unit + Testcontainers integration tests (needs Docker)
	mvn -B verify

up: build         ## Build images and start the whole platform locally
	docker compose up -d --build
	@echo "Gateway http://localhost:8080 | Admin http://localhost:3000 | Mail http://localhost:8025"

down:
	docker compose down

logs:
	docker compose logs -f --tail=100

smoke:            ## End-to-end booking -> payment -> confirm -> cancel -> refund
	./scripts/e2e-smoke.sh

k8s-local:        ## Deploy to kind/minikube (images must be loaded into the cluster)
	kubectl apply -k infra/k8s/overlays/local

clean:
	mvn -q clean; docker compose down -v
