#!/usr/bin/env bash
# Builds and starts our own call text program beside the CRM. Does not touch the CRM or its files.
#   bash start.sh          start it, or replace it with the version in this folder
#   docker rm -f call-text take it away again; the CRM then goes on with Groq by itself
set -euo pipefail
cd "$(dirname "$0")"

CRM="${CRM_CONTAINER:-salescrm-app}"
NETWORK="$(docker inspect -f '{{range $name, $_ := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$CRM" 2>/dev/null | head -n 1 || true)"
[ -n "$NETWORK" ] || { echo "The CRM container $CRM is not running, nothing was changed."; exit 1; }

free_disk=$(df -Pm "$(docker info -f '{{.DockerRootDir}}')" 2>/dev/null | awk 'NR==2 {print $4}' || true)
if [ "${free_disk:-99999}" -lt 4000 ]; then echo "Only ${free_disk} MB of disk is free, 4000 are needed. Nothing was changed."; exit 1; fi
free_memory=$(awk '/MemAvailable/ {print int($2 / 1024)}' /proc/meminfo)
if [ "$free_memory" -lt 1500 ]; then echo "Only ${free_memory} MB of memory is free, 1500 are needed. Nothing was changed."; exit 1; fi

echo "Building, the first time this downloads about 0.5 GB..."
DOCKER_BUILDKIT=1 docker build -t call-text:latest .

docker rm -f call-text >/dev/null 2>&1 || true
# Never more than 2 processors and 1 GB, and only what the CRM leaves; if memory runs out, this ends first.
docker run -d --name call-text --network "$NETWORK" --restart unless-stopped \
    --cpus 2 --cpu-shares 64 --memory 1g --memory-swap 1g --oom-score-adj 1000 --pids-limit 128 \
    --read-only --tmpfs /tmp:size=80m,mode=1777 --cap-drop ALL --security-opt no-new-privileges \
    --log-opt max-size=5m --log-opt max-file=2 \
    call-text:latest >/dev/null

for _ in $(seq 20); do
    if docker exec call-text python -c "import urllib.request as u; u.urlopen('http://127.0.0.1:8000/health', timeout=2)" 2>/dev/null; then
        echo "Ready. The CRM uses it within a minute."
        exit 0
    fi
    sleep 1
done
echo "It did not start. The CRM goes on without it. What it says:"
docker logs --tail 20 call-text
exit 1
