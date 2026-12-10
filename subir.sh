#!/usr/bin/env bash
# Sobe o Quiz do Cerne no Docker e abre o túnel do Cloudflare. Ctrl+C encerra o túnel; depois: docker compose down
set -euo pipefail
cd "$(dirname "$0")"
export CHAVE="${CHAVE:-$(head -c 6 /dev/urandom | od -An -tx1 | tr -d ' \n')}"
docker compose up --build -d
echo "Esperando o quiz responder..."
for _ in $(seq 1 30); do curl -fs -o /dev/null http://127.0.0.1:8088/ && break; sleep 1; done
echo
echo "Chave do professor: $CHAVE"
echo "Teste local:        http://localhost:8088/professor#$CHAVE"
echo "Abrindo o túnel; procure a linha com https://....trycloudflare.com"
echo "Professor (projetar): https://<endereço>/professor#$CHAVE"
echo
exec cloudflared tunnel --no-autoupdate --url http://127.0.0.1:8088
