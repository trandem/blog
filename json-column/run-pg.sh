#!/usr/bin/env bash
cd "$(dirname "$0")"; docker compose up -d --wait postgres
for f in ${@:-pg/*.sql}; do docker compose exec -T postgres psql -U postgres -X -q < "$f" 2>&1 | tee "results/pg-$(basename "$f" .sql).txt"; done
