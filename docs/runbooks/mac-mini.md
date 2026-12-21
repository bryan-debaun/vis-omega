# Run the hub on the Mac mini

Sets up the Mac mini as the always-on server for the phone, TVs and browsers. Do the steps in
order the first time. Commands go in the Terminal app.

## 1. Keep the Mac awake

While the Mac sleeps, nothing can reach the hub. The screen can still turn off.

```sh
sudo pmset -a sleep 0 autorestart 1
pmset -g | grep -E ' (sleep|autorestart) '
```

The first command asks for your Mac password. The second should show `sleep 0` and
`autorestart 1`.

The same settings are in **System Settings → Energy**: turn on **Prevent automatic sleeping
when the display is off** and **Start up automatically after a power failure**.

## 2. Install Docker Desktop

1. Download it from [docker.com](https://www.docker.com/products/docker-desktop/) and open it
   once to finish the setup.
2. In Docker Desktop, go to **Settings → General** and turn on **Start Docker Desktop when you
   sign in to your computer**.

Docker only starts after someone signs in. After a restart or power cut, sign in to the Mac to
bring the hub back.

## 3. Give the Mac a fixed address

In your router's settings, reserve an IP address for the Mac mini, so devices can always find
it. This shows the current one (the first is usually Ethernet, the second Wi-Fi):

```sh
ipconfig getifaddr en0; ipconfig getifaddr en1
```

## 4. Get the project

```sh
git clone https://github.com/bryan-debaun/vis-omega.git
cd vis-omega
```

If the Mac offers to install the command line developer tools, accept, then run it again.

## 5. Create the settings file

This makes `.env` with a new password and token, and lets other devices on your network
connect. It does nothing if the file already exists.

```sh
[ -e .env ] || cat > .env <<EOF
POSTGRES_PASSWORD=$(openssl rand -hex 32)
HUB_TOKEN=$(openssl rand -hex 32)
HUB_TZ=America/Chicago
HUB_BIND=0.0.0.0
EOF
chmod 600 .env
```

- Never commit `.env` or share it. Git already ignores it.
- Don't change `POSTGRES_PASSWORD` later. The database keeps the first one it was given.
- The phone and TV apps will need the token. To see it: `grep HUB_TOKEN .env`

## 6. Start the hub

```sh
docker compose up -d --build --wait
curl -i http://127.0.0.1:8080/healthz
```

The second command should print `HTTP/1.1 200 OK`. From now on, the hub starts whenever Docker
does.

## 7. Check it from another device

On your phone, using the same home network, open `http://MAC_IP:8080/healthz` with the address
from step 3. A blank page means it works.

If it can't connect, check **System Settings → Network → Firewall**. If the firewall is on,
allow incoming connections for Docker.

Connections are not encrypted, so never forward ports 8080 or 8081 on your router.

## Everyday tasks

Run these from the `vis-omega` folder.

| Task | Command |
| --- | --- |
| Update to the latest version | `git pull && docker compose up -d --build --wait` |
| Send new versions to the phone and TV | `scripts/publish-apps.sh`, after updating the hub |
| See if it is running | `docker compose ps` |
| Read the log | `docker compose logs --tail 50 hub` |
| Change how often something is due | Edit `everyDays` in `hub/config/trackers.json` and save. No restart. |
| Stop it, keeping all entries | `docker compose down` |

**Never run `docker compose down -v`.** The `-v` deletes every entry.

Changes to `hub/config` are part of the repository. Commit them, or `git pull` may refuse to
update until you do.

## Back up

```sh
scripts/install-backup.sh
```

This saves the database to `~/backups/vis-omega` every night at 4:15 and keeps the newest 30.
The log is `~/Library/Logs/vis-omega-backup.log`. Run it again after changing
`scripts/backup-db.sh`, because the nightly job uses its own copy. To save one now, run
`scripts/backup-db.sh`.

The backups are on the same disk as the database, so copy them to another drive now and then.
They hold your personal data, so keep them private.

## Restore a backup

This replaces everything in the database with the backup. Make a fresh backup first.

```sh
docker compose stop hub
docker compose exec -T db dropdb -U hub hub
docker compose exec -T db createdb -U hub hub
docker compose exec -T db pg_restore -U hub -d hub --exit-on-error < ~/backups/vis-omega/NAME.dump
docker compose up -d --wait
```
