# Report server

Receives the car reports that users send from the app ("Report my car" → Send) and posts each one
as a public issue in this repository. It runs at `report.evbi.coraxx.net`.

**It stores nothing.** No database, no files, no IP addresses. The log has one line per request
with method, path, status and duration only. The rate limit counts in memory with salted hashes
that change on every start. Caddy, in front of it, writes no access log.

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

On the server, with Docker and the DNS record `report.evbi.coraxx.net` pointing to it
(ports 80 and 443 open):

```bash
git clone https://github.com/coraxx/EvBatteryInspector.git
cd EvBatteryInspector/Server
cp .env.example .env
chmod 600 .env
nano .env                      # paste the token after GITHUB_TOKEN=
docker compose up -d --build
curl https://report.evbi.coraxx.net/health    # {"ok": true}
```

`.env` holds the token. It is listed in `.gitignore` and must never be committed. To renew the
token, edit `.env` and run `docker compose up -d`.

If the server already has a reverse proxy, leave out the `caddy` service, publish nothing but
let the proxy forward `report.evbi.coraxx.net` to `report:8080`, and keep its access log off.

Logs: `docker compose logs report`. Update: `git pull && docker compose up -d --build`.

## Tests

```bash
python3 Server/test_server.py
```

They run the server against a fake GitHub, so nothing is posted.
