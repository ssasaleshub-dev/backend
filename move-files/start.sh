#!/usr/bin/env bash
# Moves the CRM's files from the old R2 bucket to our own one and makes the CRM use it from then on.
# Before: push the backend, wait until it is live, and put the five CLOUDFLARE_R2_ lines into the .env file.
#   bash start.sh          can be run again if it stops: until the last step the CRM goes on with the old bucket
# Nothing is deleted from the old bucket. The CRM is offline for about a minute near the end.
set -euo pipefail
umask 077
here="$(cd "$(dirname "$0")" && pwd)"

APP_DIR="${APP_DIR:-/root/apps/backend}"
APP="${CRM_CONTAINER:-salescrm-app}"
DB="${DB_CONTAINER:-salescrm-postgres}"
BACKUPS="${BACKUPS:-/root}"
OLD_SETTINGS="$here/../src/main/resources/config/application-prod.yml"

stop() { echo "STOPPED: $*"; exit 1; }
new() { sed -n "s/^CLOUDFLARE_R2_$1=//p" "$APP_DIR/.env" | tail -n 1 | tr -d "\r\"' "; }
old() { sed -n "s/.*[$]{CLOUDFLARE_R2_$1:\(.*\)}.*/\1/p" "$OLD_SETTINGS" | tr -d '\r'; }
sql() { docker exec -i "$DB" sh -c 'psql -X -q -A -t -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"' sql "$@"; }

[ -f "$APP_DIR/.env" ] || stop "there is no $APP_DIR/.env"
for name in ENDPOINT BUCKET_NAME ACCESS_KEY_ID SECRET_ACCESS_KEY PUBLIC_DOMAIN; do
    [ -n "$(new $name)" ] || stop "CLOUDFLARE_R2_$name is missing in $APP_DIR/.env. Nothing was changed."
    [ -n "$(old $name)" ] || stop "the old $name was not found in application-prod.yml. Nothing was changed."
done
new_bucket="$(new BUCKET_NAME)"; old_bucket="$(old BUCKET_NAME)"
new_link="$(new PUBLIC_DOMAIN | sed 's#/*$##')"; old_link="$(old PUBLIC_DOMAIN | sed 's#/*$##')"
[ "$new_link" != "$old_link" ] && [ "$(new ENDPOINT)/$new_bucket" != "$(old ENDPOINT)/$old_bucket" ] || stop "the new bucket in .env is the old one. Nothing was changed."
case "$new_link" in http*://*) ;; *) stop "CLOUDFLARE_R2_PUBLIC_DOMAIN must start with https://. Nothing was changed." ;; esac

# The keys go to the copy program by name only, so they are not seen in the list of running programs
for side in OLD NEW; do
    get="$(echo $side | tr A-Z a-z)"
    export "RCLONE_CONFIG_${side}_TYPE=s3" "RCLONE_CONFIG_${side}_PROVIDER=Cloudflare" "RCLONE_CONFIG_${side}_REGION=auto" \
        "RCLONE_CONFIG_${side}_NO_CHECK_BUCKET=true" "RCLONE_CONFIG_${side}_ENDPOINT=$($get ENDPOINT)" \
        "RCLONE_CONFIG_${side}_ACCESS_KEY_ID=$($get ACCESS_KEY_ID)" "RCLONE_CONFIG_${side}_SECRET_ACCESS_KEY=$($get SECRET_ACCESS_KEY)"
done
files() {
    local keys=() side part
    for side in OLD NEW; do for part in TYPE PROVIDER REGION NO_CHECK_BUCKET ENDPOINT ACCESS_KEY_ID SECRET_ACCESS_KEY; do keys+=(-e "RCLONE_CONFIG_${side}_$part"); done; done
    docker run --rm -i "${keys[@]}" rclone/rclone:1.76.1 --log-level ERROR --retries 3 "$@"
}

FOLDERS="call-recordings:call-recording documents:client-documents avatars:staff-user-asserts chat:chat-files tones:reminder-tones"
copy_files() {
    local pair skip=()
    for pair in $FOLDERS; do
        skip+=(--exclude "/${pair%%:*}/**")
        files copy "old:$old_bucket/${pair%%:*}" "new:$new_bucket/${pair#*:}" || stop "copying ${pair%%:*} failed"
        files check --one-way "old:$old_bucket/${pair%%:*}" "new:$new_bucket/${pair#*:}" || stop "${pair%%:*} is not the same in both buckets"
    done
    # Whatever else is there keeps its name
    files copy "${skip[@]}" "old:$old_bucket" "new:$new_bucket" || stop "copying the other files failed"
    files check --one-way "${skip[@]}" "old:$old_bucket" "new:$new_bucket" || stop "the other files are not the same in both buckets"
}

echo "1. Looking at both buckets and the database"
docker pull -q rclone/rclone:1.76.1 >/dev/null
count="$(files lsf -R --files-only "old:$old_bucket" | wc -l)" || stop "the old bucket cannot be read. Nothing was changed."
[ "$count" -gt 0 ] || stop "the old bucket is empty. Nothing was changed."
echo move-test | files rcat "new:$new_bucket/move-test.txt" || stop "nothing can be written to $new_bucket, look at the endpoint and the two keys. Nothing was changed."
for _ in 1 2 3 4 5 6; do
    seen="$(curl -fsS -m 15 "$new_link/move-test.txt" 2>/dev/null || true)"
    [ "$seen" = move-test ] && break
    sleep 5
done
files deletefile "new:$new_bucket/move-test.txt" || true
[ "$seen" = move-test ] || stop "files of $new_bucket do not open at $new_link, look at the bucket's public access. Nothing was changed."
left="$(sql -v old="$old_link" -v new="$new_link" -v change=no < "$here/links.sql" | tail -n 1)"
case "$left" in ''|*[!0-9]*) stop "the links could not be counted. Nothing was changed." ;; esac
if [ "$left" = 0 ] && [ "$(docker exec "$APP" printenv CLOUDFLARE_R2_BUCKET_NAME 2>/dev/null)" = "$new_bucket" ]; then
    echo "Already done: the CRM uses $new_bucket and no link goes to the old bucket."; exit 0
fi
echo "   $count files in the old bucket, $left places in the database point to them"

echo "2. Copying the files, the CRM goes on as usual"
copy_files

echo "3. Giving the CRM the new settings"
cd "$APP_DIR"
saved="docker-compose.yml.before-file-move"
cp docker-compose.yml "$saved"
offline=no
back() {
    code=$?
    [ "$code" = 0 ] && return
    cp "$saved" docker-compose.yml
    if [ "$offline" = yes ]; then docker start "$APP" >/dev/null && echo "The CRM runs again with the old bucket."; fi
}
trap back EXIT
if ! grep -q 'CLOUDFLARE_R2_ENDPOINT' docker-compose.yml; then
    sed -i -E '/^ *META_CAPI_DATASET_ID:/{
        h
        s/^( *).*/\1CLOUDFLARE_R2_ENDPOINT:\n\1CLOUDFLARE_R2_BUCKET_NAME:\n\1CLOUDFLARE_R2_ACCESS_KEY_ID:\n\1CLOUDFLARE_R2_SECRET_ACCESS_KEY:\n\1CLOUDFLARE_R2_PUBLIC_DOMAIN:/
        x
        G
    }' docker-compose.yml
fi
docker compose config 2>/dev/null | grep -qE "CLOUDFLARE_R2_BUCKET_NAME: \"?$new_bucket\"?\$" || stop "the settings could not be added to docker-compose.yml, it is as before"

echo "4. The CRM is offline for about a minute: last files and links"
offline=yes
docker stop "$APP" >/dev/null
copy_files
backup="$BACKUPS/before-file-move-$(date +%Y%m%d-%H%M%S).sql.gz"
docker exec "$DB" sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB"' | gzip > "$backup" || stop "the database could not be saved first"
left="$(sql -v old="$old_link" -v new="$new_link" -v change=yes < "$here/links.sql" | tail -n 1)" || stop "the links were not changed"
[ "$left" = 0 ] || stop "$left links still go to the old bucket"

docker compose up -d --no-deps --force-recreate "$(docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}}' "$APP")" >/dev/null 2>&1 || stop "the CRM did not start with the new settings, look at: docker logs $APP"
offline=no
trap - EXIT
for _ in $(seq 60); do
    [ "$(docker inspect -f '{{.State.Health.Status}}' "$APP" 2>/dev/null)" = healthy ] && break
    sleep 3
done
[ "$(docker inspect -f '{{.State.Health.Status}}' "$APP")" = healthy ] || stop "the files and links are moved, but the CRM is not ready after 3 minutes, look at: docker logs --tail 50 $APP"
echo "DONE: $count files are in $new_bucket and the CRM uses it from now on. Database before the change: $backup"
