#!/bin/bash
# Saves the hub's database to a dated file and keeps the newest few.
# To run it every night on a Mac: scripts/install-backup.sh
#
#   scripts/backup-db.sh                                  # ~/backups/vis-omega, keeps 30
#   BACKUP_DIR=/Volumes/x KEEP=60 scripts/backup-db.sh
set -euo pipefail

# launchd starts jobs with a bare PATH that does not include docker.
export PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.docker/bin:/Applications/Docker.app/Contents/Resources/bin"

dir="${BACKUP_DIR:-$HOME/backups/vis-omega}"
keep="${KEEP:-30}"
[[ "$keep" =~ ^[1-9][0-9]*$ ]] || { echo "KEEP must be a whole number, 1 or more" >&2; exit 1; }

# Found by label, so this needs no access to the repo's folder.
db="$(docker ps -q -f label=com.docker.compose.project=vis-omega -f label=com.docker.compose.service=db)"
[[ -n "$db" ]] || { echo "$(date '+%F %T') FAILED: the database is not running" >&2; exit 1; }

umask 077 # personal health data: readable by you only
mkdir -p "$dir"
file="$dir/vis-omega-$(date +%Y%m%d-%H%M%S).dump"
# Written under another name first, so a failed run never looks like a backup.
trap 'rm -f "$file.partial"' EXIT

docker exec "$db" pg_dump -U hub -Fc hub >"$file.partial"
# Reading the table of contents catches an empty or cut-off file.
docker exec -i "$db" pg_restore --list <"$file.partial" >/dev/null
mv "$file.partial" "$file"

# Names sort by date, so everything after the newest $keep is old.
ls -1 "$dir"/vis-omega-*.dump | sort -r | tail -n +"$((keep + 1))" | while IFS= read -r old; do
    rm -- "$old"
done

echo "$(date '+%F %T') wrote $file ($(du -h "$file" | cut -f1 | tr -d ' '))"
