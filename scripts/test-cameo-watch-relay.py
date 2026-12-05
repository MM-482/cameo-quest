#!/usr/bin/env python3
"""Local HTTPS fixture. The generated server certificate and tokens are destroyed after the run."""

from __future__ import annotations

import argparse
import http.client
import importlib.util
import json
from pathlib import Path
import secrets
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest


sys.dont_write_bytecode = True
RELAY = Path(__file__).with_name("cameo-watch-relay.py")
SPEC = importlib.util.spec_from_file_location("cameo_watch_relay", RELAY)
relay = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = relay
SPEC.loader.exec_module(relay)
OPENSSL = ""


class LocalRelayTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="cameo-relay-test-")
        self.addCleanup(self.directory.cleanup)
        root = Path(self.directory.name)
        cert, key = root / "cert.pem", root / "key.pem"
        subprocess.run([OPENSSL, "req", "-x509", "-nodes", "-newkey", "rsa:2048", "-days", "1",
                        "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                        "-keyout", str(key), "-out", str(cert)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.operator = secrets.token_urlsafe(36)
        self.server = relay.secured_server(("127.0.0.1", 0), self.operator, str(cert), str(key), poll=.025)
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()
        self.addCleanup(self.stop)
        self.trust = ssl.create_default_context(cafile=str(cert))

    def stop(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join(2)

    def request(self, method, route, data=None, token=None, link=None, trust=None):
        context = trust if trust is not None else self.trust
        with_connection = http.client.HTTPSConnection("localhost", self.server.server_port, context=context, timeout=3)
        try:
            headers = {}
            if token is not None:
                headers["Authorization"] = "Bearer " + token
            if link is not None:
                headers["X-Cameo-Link"] = link
            with_connection.request(method, route, body=data, headers=headers)
            response = with_connection.getresponse()
            return response.status, response.read()
        finally:
            with_connection.close()

    def test_two_https_seats_exchange_packets_and_close(self):
        self.assertEqual((200, b'{"protocol":1}'), self.request("GET", "/v1/status"))
        self.assertEqual(403, self.request("POST", "/v1/rooms", b"", secrets.token_urlsafe(32))[0])
        with self.assertRaises(ssl.SSLCertVerificationError):
            self.request("GET", "/v1/status", trust=ssl.create_default_context())
        status, body = self.request("POST", "/v1/rooms", b"", self.operator)
        self.assertEqual(201, status)
        room = json.loads(body)
        address = "/v1/rooms/" + room["id"]
        path = address + "/packets"
        host_link, guest_link = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
        host_packet, guest_packet = secrets.token_bytes(87), secrets.token_bytes(77)
        self.assertEqual((204, b""), self.request("POST", path, host_packet, room["host"], host_link))
        self.assertEqual((200, host_packet), self.request("GET", path, token=room["guest"], link=guest_link))
        self.assertEqual((204, b""), self.request("POST", path, guest_packet, room["guest"], guest_link))
        self.assertEqual((200, guest_packet), self.request("GET", path, token=room["host"], link=host_link))
        self.assertEqual(204, self.request("GET", path, token=room["host"], link=host_link)[0])
        self.assertEqual(404, self.request("GET", path, token=secrets.token_urlsafe(32), link=guest_link)[0])
        self.assertEqual(409, self.request("GET", path, token=room["guest"], link=secrets.token_urlsafe(16))[0])
        self.assertEqual(413, self.request("POST", path, b"x" * (relay.MAX_PACKET + 1), room["host"], host_link)[0])
        self.assertEqual(204, self.request("DELETE", address, token=room["guest"], link=guest_link)[0])
        self.assertEqual(404, self.request("GET", path, token=room["host"], link=host_link)[0])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--openssl", default=shutil.which("openssl"))
    options, rest = parser.parse_known_args()
    if not options.openssl:
        parser.error("provide an OpenSSL executable with --openssl")
    OPENSSL = options.openssl
    unittest.main(argv=[sys.argv[0], *rest])
