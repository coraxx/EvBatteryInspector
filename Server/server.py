#!/usr/bin/env python3
"""
EV Battery Inspector report server.

Takes a car report the app sends (only when the user taps Send after seeing the full text) and
posts it as a public GitHub issue. It stores nothing: no database, no files, no IP addresses, no
report contents in the log. Python standard library only, so the whole server is this file.

Environment:
  GITHUB_TOKEN      required. Fine-grained token with "Issues: read and write" on one repository.
  GITHUB_REPO       owner/name, default coraxx/EvBatteryInspector
  ISSUE_LABELS      comma separated, default "car report" (empty for none)
  PORT              default 8080
  TRUST_PROXY       where the reverse proxy connects from; only its X-Forwarded-For is believed
                    for the rate limit. "1": any private or local address (LAN, Docker, this
                    machine). Or a comma separated list of addresses and networks, for example
                    "192.168.1.10" or "172.16.0.0/12". Empty: the header is ignored.
  LIMIT_PER_CLIENT  reports per client per hour, default 5
  LIMIT_TOTAL       reports in total per hour, default 60
  GITHUB_API        default https://api.github.com (the tests point it at a fake)
"""

import hashlib
import ipaddress
import json
import os
import re
import secrets
import sys
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

FORMAT = 1
MAX_BYTES = 128 * 1024
MAX_BODY = 65000  # GitHub takes at most 65536 characters per issue
MAX_TITLE = 150
TITLE_PREFIX = "Car report: "

GITHUB_TOKEN = os.environ.get("GITHUB_TOKEN", "").strip()
GITHUB_REPO = os.environ.get("GITHUB_REPO", "coraxx/EvBatteryInspector").strip()
GITHUB_API = os.environ.get("GITHUB_API", "https://api.github.com").rstrip("/")
LABELS = [l.strip() for l in os.environ.get("ISSUE_LABELS", "car report").split(",") if l.strip()]
PORT = int(os.environ.get("PORT", "8080"))


def proxy_networks(setting):
    setting = setting.strip()
    if setting == "1":
        return "private"
    return [ipaddress.ip_network(part.strip(), strict=False) for part in setting.split(",") if part.strip()]


def trusted_proxy(peer, networks):
    """Whether the connection comes from the reverse proxy. Someone reaching the port directly
    from the internet could otherwise pick any address in X-Forwarded-For and skip the limit."""
    try:
        address = ipaddress.ip_address(peer)
    except ValueError:
        return False
    if address.version == 6 and address.ipv4_mapped:
        address = address.ipv4_mapped
    if networks == "private":
        return address.is_private or address.is_loopback or address.is_link_local
    return any(address in network for network in networks)


TRUST_PROXY = proxy_networks(os.environ.get("TRUST_PROXY", ""))
LIMIT_PER_CLIENT = int(os.environ.get("LIMIT_PER_CLIENT", "5"))
LIMIT_TOTAL = int(os.environ.get("LIMIT_TOTAL", "60"))


def log(message):
    # Method, path, status and time only. Never addresses, user agents or report contents.
    print(time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), message, flush=True)


class RateLimit:
    """Counts reports per hour in memory. Clients are kept as salted hashes, never as addresses,
    and the salt is new on every start, so nothing can be traced back."""

    def __init__(self, per_client, total):
        self.per_client, self.total = per_client, total
        self.salt = secrets.token_bytes(16)
        self.lock = threading.Lock()
        self.clients = {}
        self.all = []

    def allow(self, client, now=None):
        now = time.time() if now is None else now
        key = hashlib.sha256(self.salt + client.encode()).hexdigest()[:16]
        with self.lock:
            cutoff = now - 3600
            self.all = [t for t in self.all if t > cutoff]
            for k in list(self.clients):
                self.clients[k] = [t for t in self.clients[k] if t > cutoff]
                if not self.clients[k]:
                    del self.clients[k]
            mine = self.clients.get(key, [])
            if len(mine) >= self.per_client or len(self.all) >= self.total:
                return False
            mine.append(now)
            self.clients[key] = mine
            self.all.append(now)
            return True


# A VIN: 17 characters without I, O and Q, with at least one letter that hex cannot contain,
# so that hex dumps of answers are left alone.
VIN = re.compile(r"\b(?=[A-HJ-NPR-Z0-9]*[G-HJ-NPR-Z])[A-HJ-NPR-Z0-9]{17}\b")
MENTION = re.compile(r"@(?=[A-Za-z0-9])")


def clean(text):
    """Second safety net after the app: shortens anything that looks like a full VIN and keeps
    @names from notifying GitHub users."""
    text = VIN.sub(lambda m: m.group(0)[:11] + "******", text)
    return MENTION.sub("@​", text)


class TooLarge(Exception):
    pass


def check(data):
    """Returns (title, body) of a valid report, or raises ValueError with the reason."""
    if not isinstance(data, dict) or data.get("format") != FORMAT:
        raise ValueError("unknown report format")
    title, body = data.get("title"), data.get("body")
    if not isinstance(title, str) or not isinstance(body, str):
        raise ValueError("title and body are required")
    title = " ".join(title.split())
    if not title.startswith(TITLE_PREFIX) or len(title) > MAX_TITLE:
        raise ValueError("invalid title")
    if len(body) > MAX_BODY:
        raise TooLarge()
    if not body.startswith("## Vehicle") or f"report format {FORMAT}" not in body:
        raise ValueError("not a car report")
    return clean(title), clean(body)


def create_issue(title, body):
    """Posts the issue and returns its address."""
    payload = {"title": title, "body": body}
    if LABELS:
        payload["labels"] = LABELS
    request = urllib.request.Request(
        f"{GITHUB_API}/repos/{GITHUB_REPO}/issues",
        data=json.dumps(payload).encode(),
        method="POST",
        headers={
            "Authorization": f"Bearer {GITHUB_TOKEN}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "Content-Type": "application/json",
            "User-Agent": "evbi-report-server",
        },
    )
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response).get("html_url")


limits = RateLimit(LIMIT_PER_CLIENT, LIMIT_TOTAL)


class Handler(BaseHTTPRequestHandler):
    server_version = "evbi-report"
    sys_version = ""
    timeout = 15

    def log_message(self, *args):
        pass  # the default would log the client address

    def reply(self, status, data):
        out = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(out)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(out)
        log(f"{self.command} {self.path.split('?')[0][:40]} {status} {int((time.time() - self.started) * 1000)} ms")

    def do_GET(self):
        self.started = time.time()
        if self.path == "/health":
            self.reply(200, {"ok": True})
        else:
            self.reply(404, {"error": "not found"})

    # Status badges and uptime monitors ask with HEAD: same answer as GET, without the body.
    do_HEAD = do_GET

    def do_POST(self):
        self.started = time.time()
        if self.path != "/v1/reports":
            return self.reply(404, {"error": "not found"})
        if not self.headers.get("User-Agent", "").startswith("EVBatteryInspector/"):
            return self.reply(403, {"error": "reports come from the app"})
        if not self.headers.get("Content-Type", "").startswith("application/json"):
            return self.reply(415, {"error": "JSON expected"})
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            return self.reply(411, {"error": "length required"})
        if length <= 0 or length > MAX_BYTES:
            return self.reply(413, {"error": "report too large"})
        try:
            title, body = check(json.loads(self.rfile.read(length)))
        except (json.JSONDecodeError, UnicodeDecodeError):
            return self.reply(400, {"error": "invalid JSON"})
        except TooLarge:
            return self.reply(413, {"error": "report too large"})
        except ValueError as e:
            return self.reply(400, {"error": str(e)})

        client = self.client_address[0]
        if TRUST_PROXY and trusted_proxy(client, TRUST_PROXY):
            client = self.headers.get("X-Forwarded-For", client).split(",")[-1].strip()
        if not limits.allow(client):
            return self.reply(429, {"error": "too many reports, please try again later"})

        try:
            url = create_issue(title, body)
        except urllib.error.HTTPError as e:
            log(f"GitHub answered {e.code}")
            return self.reply(502, {"error": "GitHub did not accept the report"})
        except Exception as e:
            log(f"GitHub not reachable: {type(e).__name__}")
            return self.reply(502, {"error": "GitHub not reachable"})
        self.reply(201, {"url": url})


def main():
    if not GITHUB_TOKEN:
        sys.exit("GITHUB_TOKEN is not set")
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    log(f"listening on {PORT}, posting to {GITHUB_REPO}")
    server.serve_forever()


if __name__ == "__main__":
    main()
