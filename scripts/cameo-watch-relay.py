#!/usr/bin/env python3
"""Optional HTTPS transport for two Cameo viewers. The service never holds media or end-to-end keys."""

from __future__ import annotations

import argparse
from collections import deque
from dataclasses import dataclass, field
import hashlib
import hmac
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
import re
import secrets
import ssl
import threading
import time
from typing import Optional


MAX_PACKET = 8192
MAX_ROOMS = 40
MAX_MAILBOX = 12
INVITE_SECONDS = 120
ROOM_SECONDS = 4 * 3600
POLL_SECONDS = 9
ID = re.compile(r"^[A-Za-z0-9_-]{22}$")
TOKEN = re.compile(r"^[A-Za-z0-9_-]{43}$")
MAILBOX = re.compile(r"^/v1/rooms/([A-Za-z0-9_-]{22})(/packets)?$")


def digest(value: str) -> bytes:
    return hashlib.sha256(value.encode("utf-8")).digest()


@dataclass
class Room:
    seats: tuple[bytes, bytes]
    created: float
    claims: list[Optional[str]] = field(default_factory=lambda: [None, None])
    queues: tuple[deque[bytes], deque[bytes]] = field(default_factory=lambda: (deque(), deque()))


class Mailboxes:
    def __init__(self, seconds: float = POLL_SECONDS) -> None:
        self.rooms: dict[str, Room] = {}
        self.ready = threading.Condition()
        self.poll = seconds

    def age_out(self) -> None:
        now = time.monotonic()
        expired = [key for key, room in self.rooms.items() if
                   (now - room.created >= ROOM_SECONDS or
                    room.claims[1] is None and now - room.created >= INVITE_SECONDS)]
        for key in expired:
            del self.rooms[key]
        if expired:
            self.ready.notify_all()

    def create(self) -> Optional[dict[str, str]]:
        with self.ready:
            self.age_out()
            if len(self.rooms) >= MAX_ROOMS:
                return None
            room_id = secrets.token_urlsafe(16)
            while room_id in self.rooms:
                room_id = secrets.token_urlsafe(16)
            host, guest = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
            self.rooms[room_id] = Room((digest(host), digest(guest)), time.monotonic())
            return {"id": room_id, "host": host, "guest": guest}

    def _access(self, key: str, bearer: str, link: str) -> tuple[Optional[Room], int, int]:
        self.age_out()
        room = self.rooms.get(key)
        if room is None or not TOKEN.fullmatch(bearer) or not ID.fullmatch(link):
            return None, -1, 404
        candidate = digest(bearer)
        seat = next((index for index, token in enumerate(room.seats)
                     if hmac.compare_digest(token, candidate)), -1)
        if seat < 0:
            return None, -1, 404
        if room.claims[seat] is None:
            room.claims[seat] = link
        elif not hmac.compare_digest(room.claims[seat], link):
            return None, -1, 409
        return room, seat, 200

    def write(self, key: str, bearer: str, link: str, data: bytes) -> int:
        with self.ready:
            room, seat, status = self._access(key, bearer, link)
            if room is None:
                return status
            out = room.queues[1 - seat]
            if len(out) >= MAX_MAILBOX:
                return 429
            out.append(data)
            self.ready.notify_all()
            return 204

    def read(self, key: str, bearer: str, link: str) -> tuple[int, bytes]:
        with self.ready:
            room, seat, status = self._access(key, bearer, link)
            if room is None:
                return status, b""
            queue = room.queues[seat]
            until = time.monotonic() + self.poll
            while self.rooms.get(key) is room:
                if queue:
                    return 200, queue.popleft()
                remaining = until - time.monotonic()
                if remaining <= 0:
                    return 204, b""
                self.ready.wait(remaining)
                self.age_out()
            return 404, b""

    def close(self, key: str, bearer: str, link: str) -> int:
        with self.ready:
            room, _, status = self._access(key, bearer, link)
            if room is None:
                return status
            del self.rooms[key]
            self.ready.notify_all()
            return 204


class RelayServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 48

    def __init__(self, address: tuple[str, int], create_token: str, poll: float = POLL_SECONDS) -> None:
        if re.fullmatch(r"[A-Za-z0-9_-]{32,256}", create_token) is None:
            raise ValueError("CAMEO_RELAY_CREATE_TOKEN must contain 32 to 256 URL-safe characters.")
        self.create_token = digest(create_token)
        self.mailbox = Mailboxes(poll)
        self.slots = threading.BoundedSemaphore(48)
        super().__init__(address, RelayRequest)

    def get_request(self):
        client, address = super().get_request()
        client.settimeout(14)
        return client, address

    def process_request(self, request, client_address) -> None:
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address) -> None:
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()

    def handle_error(self, request, client_address) -> None:
        # Never log a request target, bearer, decrypted payload, or invite.
        pass


class RelayRequest(BaseHTTPRequestHandler):
    server: RelayServer
    protocol_version = "HTTP/1.1"
    server_version = "CameoRelay/1"
    sys_version = ""

    def log_message(self, format, *args) -> None:
        pass

    def reply(self, status: int, body: bytes = b"", kind: str = "application/octet-stream") -> None:
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        if body:
            self.wfile.write(body)

    def bearer(self) -> str:
        value = self.headers.get("Authorization", "")
        return value[7:] if value.startswith("Bearer ") and len(value) <= 263 else ""

    def body(self, low: int, high: int) -> Optional[bytes]:
        lengths = self.headers.get_all("Content-Length", [])
        length = lengths[0] if len(lengths) == 1 else ""
        if self.headers.get_all("Transfer-Encoding", []) or not length.isascii() or not length.isdecimal() or len(length) > 6:
            return None
        count = int(length)
        if not low <= count <= high:
            return None
        data = self.rfile.read(count)
        return data if len(data) == count else None

    def do_GET(self) -> None:
        if self.path == "/v1/status":
            self.reply(200, b'{"protocol":1}', "application/json")
            return
        target = MAILBOX.fullmatch(self.path)
        if target is None or target[2] is None:
            self.reply(404)
            return
        status, data = self.server.mailbox.read(target[1], self.bearer(), self.headers.get("X-Cameo-Link", ""))
        self.reply(status, data)

    def do_POST(self) -> None:
        if self.path == "/v1/rooms":
            if not hmac.compare_digest(self.server.create_token, digest(self.bearer())):
                self.reply(403)
            elif self.body(0, 0) is None:
                self.reply(400)
            else:
                created = self.server.mailbox.create()
                self.reply(201, json.dumps(created).encode("utf-8"), "application/json") if created else self.reply(503)
            return
        target = MAILBOX.fullmatch(self.path)
        if target is None or target[2] is None:
            self.reply(404)
            return
        packet = self.body(1, MAX_PACKET)
        if packet is None:
            self.reply(413)
            return
        self.reply(self.server.mailbox.write(target[1], self.bearer(), self.headers.get("X-Cameo-Link", ""), packet))

    def do_DELETE(self) -> None:
        target = MAILBOX.fullmatch(self.path)
        if target is None or target[2] is not None:
            self.reply(404)
            return
        self.reply(self.server.mailbox.close(target[1], self.bearer(), self.headers.get("X-Cameo-Link", "")))


def secured_server(address: tuple[str, int], create_token: str, cert: str, key: str,
                   poll: float = POLL_SECONDS) -> RelayServer:
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)
    server = RelayServer(address, create_token, poll)
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    return server


def main() -> None:
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--bind", default="127.0.0.1")
    cli.add_argument("--port", type=int, default=8443)
    cli.add_argument("--cert", required=True, help="PEM certificate chain")
    cli.add_argument("--key", required=True, help="PEM TLS private key")
    args = cli.parse_args()
    token = os.environ.get("CAMEO_RELAY_CREATE_TOKEN", "")
    with secured_server((args.bind, args.port), token, args.cert, args.key) as server:
        print("Cameo HTTPS relay listening.", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
