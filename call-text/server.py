"""POST /text {"url": ...} -> {"tamil": ...}, POST /wave {"url": ...} -> {"wave": ...}.

One recording at a time, only for the CRM next to it.
"""

import json
import select
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_WORK_SECONDS = 60 * 60
one_at_a_time = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    timeout = 30

    def do_GET(self):
        self.answer(200 if self.path == "/health" else 404, {"wave": True})

    def do_POST(self):
        size = self.headers.get("Content-Length", "")
        if self.path not in ("/text", "/wave") or not size.isdigit() or int(size) > 8192:
            return self.answer(400, {})
        try:
            url = json.loads(self.rfile.read(int(size)))["url"]
            if not isinstance(url, str) or "\n" in url:
                raise ValueError
        except (ValueError, KeyError, TypeError):
            return self.answer(400, {})
        # A moment for the one before, when the CRM has just stopped waiting for it
        if not one_at_a_time.acquire(timeout=3):
            return self.answer(503, {})
        try:
            status, result = self.work(url, self.path[1:])
        finally:
            one_at_a_time.release()
        self.answer(status, result)

    def work(self, url, job):
        start = time.monotonic()
        worker = subprocess.Popen([sys.executable, "/app/work.py", job], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        output = []
        reader = threading.Thread(target=lambda: output.append(worker.stdout.read()), daemon=True)
        try:
            reader.start()
            worker.stdin.write(url.encode() + b"\n")
            worker.stdin.close()
            while worker.poll() is None:
                if time.monotonic() - start > MAX_WORK_SECONDS:
                    return self.told(job, start, 504, {})
                if self.caller_is_gone():
                    return self.told(job, start, 499, {})
                time.sleep(0.3)
            reader.join(10)
            if worker.returncode != 0:
                return self.told(job, start, 500, {})
            result = json.loads(output[0])
            return self.told(job, start, 422 if "problem" in result else 200, result)
        except (OSError, ValueError, IndexError):
            return self.told(job, start, 500, {})
        finally:
            worker.kill()
            worker.wait()

    def caller_is_gone(self):
        """The CRM was restarted: nobody waits for this text any more."""
        try:
            ready, _, _ = select.select([self.connection], [], [], 0)
            return bool(ready) and self.connection.recv(1, socket.MSG_PEEK) == b""
        except OSError:
            return True

    @staticmethod
    def told(job, start, status, result):
        """Never what was said, and not which recording."""
        print(f"{job}: {status} {result.get('problem', '')} after {time.monotonic() - start:.0f} s", flush=True)
        return status, result

    def answer(self, status, body):
        data = json.dumps(body).encode()
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        except OSError:
            pass

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("", 8000), Handler).serve_forever()
