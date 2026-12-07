"""Tests the report server against a fake GitHub: python3 Server/test_server.py"""

import json
import os
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

received = []


class FakeGitHub(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        received.append((self.path, self.headers.get("Authorization"), json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
        out = json.dumps({"html_url": "https://github.com/test/repo/issues/1"}).encode()
        self.send_response(201)
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)


github = ThreadingHTTPServer(("127.0.0.1", 0), FakeGitHub)
threading.Thread(target=github.serve_forever, daemon=True).start()
os.environ.update(GITHUB_TOKEN="test-token", GITHUB_REPO="test/repo", LIMIT_PER_CLIENT="3",
                  GITHUB_API=f"http://127.0.0.1:{github.server_port}")

import server  # noqa: E402  (reads the environment on import)

app = ThreadingHTTPServer(("127.0.0.1", 0), server.Handler)
threading.Thread(target=app.serve_forever, daemon=True).start()
URL = f"http://127.0.0.1:{app.server_port}"
REPORT = (Path(__file__).parent.parent / "Tools/replay/report-expected.md").read_text()


def post(data, agent="EVBatteryInspector/1.8 (iOS)"):
    body = json.dumps(data).encode()
    request = urllib.request.Request(URL + "/v1/reports", data=body, method="POST",
                                     headers={"Content-Type": "application/json", "User-Agent": agent})
    try:
        with urllib.request.urlopen(request) as r:
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        with e:
            return e.code, json.load(e)


class ServerTest(unittest.TestCase):
    def setUp(self):
        received.clear()
        server.limits = server.RateLimit(3, 60)

    def test_creates_issue(self):
        status, data = post({"format": 1, "title": "Car report: Test car", "body": REPORT})
        self.assertEqual(status, 201)
        self.assertEqual(data["url"], "https://github.com/test/repo/issues/1")
        path, auth, issue = received[0]
        self.assertEqual(path, "/repos/test/repo/issues")
        self.assertEqual(auth, "Bearer test-token")
        self.assertEqual(issue["labels"], ["car report"])
        self.assertEqual(issue["title"], "Car report: Test car")

    def test_masks_vin_and_mentions(self):
        body = REPORT + "\nVIN WVWZZZ1KZAW123456, ask @someone\n62 F1 90 56 52 37 0123456789ABCDEF0\n"
        post({"format": 1, "title": "Car report: WVWZZZ1KZAW123456", "body": body})
        issue = received[0][2]
        self.assertNotIn("WVWZZZ1KZAW123456", issue["body"] + issue["title"])
        self.assertIn("WVWZZZ1KZAW******", issue["body"])
        self.assertIn("@​someone", issue["body"])
        self.assertIn("0123456789ABCDEF0", issue["body"])  # hex stays

    def test_rejects_other_things(self):
        self.assertEqual(post({"format": 2, "title": "Car report: x", "body": REPORT})[0], 400)
        self.assertEqual(post({"format": 1, "title": "Hello", "body": REPORT})[0], 400)
        self.assertEqual(post({"format": 1, "title": "Car report: x", "body": "spam"})[0], 400)
        self.assertEqual(post({"format": 1, "title": "Car report: x", "body": REPORT}, agent="curl/8")[0], 403)
        self.assertEqual(post({"format": 1, "title": "Car report: x", "body": REPORT + "x" * 70000})[0], 413)
        self.assertEqual(post({"format": 1, "title": "Car report: x", "body": REPORT + "x" * 200000})[0], 413)
        self.assertEqual(received, [])

    def test_rate_limit(self):
        for _ in range(3):
            self.assertEqual(post({"format": 1, "title": "Car report: x", "body": REPORT})[0], 201)
        self.assertEqual(post({"format": 1, "title": "Car report: x", "body": REPORT})[0], 429)

    def test_health(self):
        with urllib.request.urlopen(URL + "/health") as r:
            self.assertEqual(json.load(r), {"ok": True})
        with urllib.request.urlopen(urllib.request.Request(URL + "/health", method="HEAD")) as r:
            self.assertEqual(r.status, 200)
            self.assertEqual(r.read(), b"")

    def test_trusted_proxy(self):
        private = server.proxy_networks("1")
        for peer in ["127.0.0.1", "192.168.1.10", "172.18.0.1", "10.0.0.5", "::1", "::ffff:192.168.1.10"]:
            self.assertTrue(server.trusted_proxy(peer, private), peer)
        for peer in ["8.8.8.8", "2a00:1450::1", "not an address"]:
            self.assertFalse(server.trusted_proxy(peer, private), peer)
        listed = server.proxy_networks("192.168.1.10, 172.16.0.0/12")
        self.assertTrue(server.trusted_proxy("172.20.0.3", listed))
        self.assertFalse(server.trusted_proxy("192.168.1.11", listed))
        self.assertEqual(server.proxy_networks(""), [])


if __name__ == "__main__":
    unittest.main()
