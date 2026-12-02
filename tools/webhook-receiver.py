#!/usr/bin/env python3
"""Test receiver for the gateway webhook. Standard library only.

Checks every event like a real receiver should, and reports problems:
  - HMAC-SHA256 signature of "timestamp.raw body" (X-Gateway-Signature), constant-time compare;
  - timestamp within 5 minutes (X-Gateway-Timestamp);
  - X-Gateway-Delivery equals the body "id"; duplicates are acknowledged but reported;
  - order per phone number (events are ULIDs: a smaller id after a bigger one is out of order).

Usage:
  WEBHOOK_SECRET=whsec_... ./webhook-receiver.py [--port 8080] [--down-for 120] [--log events.jsonl]

--down-for N answers 503 for the first N seconds, to test retries ("webhook offline then back").
Set the gateway webhook URL to http://<this computer's IP>:<port>/ (the app warns about HTTP:
fine for a test on the local network).
"""
import argparse
import hashlib
import hmac
import json
import os
import signal
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock

MAX_SKEW_SECONDS = 300


def verify(secret: str, timestamp: str, body: bytes, signature: str) -> bool:
    expected = "sha256=" + hmac.new(secret.encode(), timestamp.encode() + b"." + body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, signature)


class State:
    def __init__(self, secret, down_until, log):
        self.secret, self.down_until, self.log = secret, down_until, log
        self.lock = Lock()
        self.seen = set()
        self.last_id_per_phone = {}
        self.counts = {"ok": 0, "rejected": 0, "duplicates": 0, "out_of_order": 0, "refused_503": 0}


def make_handler(state: State):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):  # quiet: we print our own lines
            pass

        def answer(self, code, text):
            self.send_response(code)
            self.send_header("Content-Type", "text/plain")
            self.end_headers()
            self.wfile.write(text.encode())

        def do_POST(self):
            body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
            now = time.time()
            if now < state.down_until:
                with state.lock:
                    state.counts["refused_503"] += 1
                print(f"503 (simulated outage, {state.down_until - now:.0f} s left) {self.headers.get('X-Gateway-Event')}")
                return self.answer(503, "down")

            event = self.headers.get("X-Gateway-Event", "")
            delivery = self.headers.get("X-Gateway-Delivery", "")
            timestamp = self.headers.get("X-Gateway-Timestamp", "")
            signature = self.headers.get("X-Gateway-Signature", "")
            problems = []
            if not verify(state.secret, timestamp, body, signature):
                problems.append("bad signature")
            if not timestamp.isdigit() or abs(now - int(timestamp)) > MAX_SKEW_SECONDS:
                problems.append("timestamp too old or invalid")
            try:
                payload = json.loads(body)
            except ValueError:
                payload, problems = {}, problems + ["body is not JSON"]
            if payload.get("id") != delivery:
                problems.append("X-Gateway-Delivery differs from body id")
            if payload.get("event") != event:
                problems.append("X-Gateway-Event differs from body event")
            if problems:
                with state.lock:
                    state.counts["rejected"] += 1
                print(f"401 REJECTED {event} {delivery}: {', '.join(problems)}")
                return self.answer(401, "; ".join(problems))

            data = payload.get("data", {})
            phone = data.get("phone") or data.get("to")
            notes = []
            with state.lock:
                if delivery in state.seen:
                    state.counts["duplicates"] += 1
                    notes.append("DUPLICATE (acknowledged, ignored)")
                else:
                    state.seen.add(delivery)
                    state.counts["ok"] += 1
                    if phone:
                        last = state.last_id_per_phone.get(phone)
                        if last and delivery < last:
                            state.counts["out_of_order"] += 1
                            notes.append(f"OUT OF ORDER (after {last})")
                        state.last_id_per_phone[phone] = max(last or "", delivery)
            masked = (phone[:4] + "…" + phone[-2:]) if phone else "-"
            detail = data.get("keyword") or data.get("reference") or (data.get("error") or {}).get("code") or ""
            print(f"200 {payload.get('createdAt')} {event:<18} {masked:<10} {detail} {' '.join(notes)}")
            if state.log:
                with open(state.log, "a") as f:
                    f.write(json.dumps({"receivedAt": now, "headers": {"event": event, "delivery": delivery}, "payload": payload}) + "\n")
            self.answer(200, "ok")

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--down-for", type=int, default=0, help="answer 503 for the first N seconds")
    parser.add_argument("--log", help="append every accepted event to this JSON-lines file")
    args = parser.parse_args()
    secret = os.environ.get("WEBHOOK_SECRET")
    if not secret:
        sys.exit("Set WEBHOOK_SECRET (Settings > Webhook > Signing secret > Copy)")
    sys.stdout.reconfigure(line_buffering=True)  # lines show up at once, even through a pipe or a file
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt))
    state = State(secret, time.time() + args.down_for, args.log)
    server = ThreadingHTTPServer(("0.0.0.0", args.port), make_handler(state))
    print(f"Listening on :{args.port}" + (f", answering 503 for {args.down_for} s" if args.down_for else "") + ". Ctrl-C to stop.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    print("\nSummary:", json.dumps(state.counts))


if __name__ == "__main__":
    main()
