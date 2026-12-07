# Report server

Receives the car reports that users send from the app ("Report my car" → Send) and posts each one
as a public issue in this repository. It runs at `report.evbi.coraxx.net`.

**It stores nothing.** No database, no files, no IP addresses. The log has one line per request
with method, path, status and duration only. The rate limit counts in memory with salted hashes
that change on every start.

The whole server is [`server.py`](server.py), Python standard library only.

## What it checks

- `POST /v1/reports` with JSON `{"format": 1, "title": "Car report: …", "body": "## Vehicle…"}`
  and the app's user agent. Anything else is refused.
- At most 65000 characters (GitHub's limit is 65536), 5 reports per client and 60 in total per
  hour (`LIMIT_PER_CLIENT`, `LIMIT_TOTAL`).
- Second safety net after the app: anything that looks like a full VIN is cut to 11 characters,
  and `@names` are broken up so that no GitHub user gets notified.
- Answers `{"url": "<issue address>"}`, or `{"error": "…"}`.

## GitHub token

Create a fine-grained personal access token that can do nothing but open issues in this one
repository:

1. GitHub → your picture → **Settings** → **Developer settings** → **Personal access tokens** →
   **Fine-grained tokens** → **Generate new token**.
2. Name: `evbi report server`. Expiration: e.g. 1 year (note the date; the server stops posting
   when it expires).
3. Resource owner: your account. Repository access: **Only select repositories** →
   `EvBatteryInspector`.
4. Permissions → Repository permissions → **Issues: Read and write**. Leave everything else at
   "No access" (Metadata read-only is added automatically).
5. Generate and copy the token (`github_pat_…`). GitHub shows it once.

Issues appear under the account that owns the token, with the report as their text.

Create the label `car report` in the repository once (Issues → Labels), or set `ISSUE_LABELS=`
empty.

## Running it

The server runs behind a reverse proxy that handles HTTPS for `report.evbi.coraxx.net`. Docker
publishes it on port 8080 of every interface (`HOST_PORT` in `.env`), so a proxy on another
machine can reach it too. The rate limit believes `X-Forwarded-For` only when the request comes
from a private or local address (`TRUST_PROXY` in `.env` narrows that to the proxy's address), so
a request sent to the port directly from the internet cannot fake its client address. To keep the
port off the internet entirely, block it in the firewall or prefix it with `127.0.0.1:` in
`compose.yaml`.

```bash
git clone https://github.com/coraxx/EvBatteryInspector.git
cd EvBatteryInspector/Server
cp .env.example .env
chmod 600 .env
nano .env                      # paste the token after GITHUB_TOKEN=
docker compose up -d --build
curl http://127.0.0.1:8080/health    # {"ok": true}
```

Point the proxy at `http://<server>:8080` for `report.evbi.coraxx.net`. It must:

- set `X-Forwarded-For` to the client address (most proxies do this by default); without it all
  clients share one rate limit,
- allow request bodies up to 128 KB,
- **not write an access log for this host**, so that no client addresses are stored.

Example for nginx:

```nginx
server {
    listen 443 ssl;
    server_name report.evbi.coraxx.net;
    # ssl_certificate ... as for your other sites
    access_log off;
    client_max_body_size 128k;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header X-Forwarded-For $remote_addr;
    }
}
```

If the proxy itself runs in Docker, `127.0.0.1` is the proxy container: put both containers into
one Docker network instead and forward to `report:8080`.

`.env` holds the token. It is listed in `.gitignore` and must never be committed. To renew the
token, edit `.env` and run `docker compose up -d`.

Logs: `docker compose logs report`. Update: `git pull && docker compose up -d --build`.

## Tests

```bash
python3 Server/test_server.py
```

They run the server against a fake GitHub, so nothing is posted.
