"""A stand-in for the online AI: it answers from a script and records everything it is sent."""
import base64
import json
import re
import pathlib
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

requests = []  # every request body, as text
rules = []     # (substring that must be on the screen, reply)
spoken = []    # sentences asked for in the online voice
# Voice models that should fail.
broken = set()
copied = []  # whether each sentence came with a voice to copy
heard = []     # formats of the recordings sent to be written out
googled = []   # (path, key header, body) of the Google speech requests


# Half a second of tone, as the speech service would send it.
TONE = (pathlib.Path(__file__).parent / "tone.mp3").read_bytes()


def reply_for(body):
    message = body["messages"][-1]["content"]
    text = message if isinstance(message, str) else message[0]["text"]
    for needle, reply in rules:
        if needle in text:
            def number(match):
                found = re.search(r'^(\d+) \S+ "%s"$' % re.escape(match.group(1)), text, re.M)
                return found.group(1) if found else "999"
            return re.sub(r"\{([^}]+)\}", number, reply)
    return "done"


class Handler(BaseHTTPRequestHandler):
    def send(self, data, kind):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        raw = self.rfile.read(int(self.headers["Content-Length"])).decode()
        if self.path.endswith(("/speech:recognize", "/text:synthesize")):
            googled.append((self.path, self.headers.get("X-Goog-Api-Key"), json.loads(raw)))
            if self.path.endswith("/speech:recognize"):
                reply = {"results": [{"alternatives": [{"transcript": "hello from google"}]}]}
            else:
                reply = {"audioContent": base64.b64encode(TONE).decode()}
            return self.send(json.dumps(reply).encode(), "application/json")
        if self.path.endswith("/audio/speech"):
            asked = json.loads(raw)
            if asked["model"] in broken:
                self.send_response(429)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            spoken.append(asked["input"])
            copied.append("input_references" in asked)
            # The real HeyGen only sends bare samples.
            if asked["model"].startswith("heygen/"):
                if asked["response_format"] != "pcm":
                    self.send_response(400)
                    self.send_header("Content-Length", "0")
                    return self.end_headers()
                return self.send(bytes(44100), "audio/pcm")
            return self.send(TONE, "audio/mpeg")
        if self.path.endswith("/audio/transcriptions"):
            heard.append(json.loads(raw)["input_audio"]["format"])
            return self.send(json.dumps({"text": "hello there"}).encode(), "application/json")
        requests.append(raw)
        body = json.loads(raw)
        answer = reply_for(body) + "\n"
        if body.get("stream"):
            out = "data: " + json.dumps({"choices": [{"delta": {"content": answer}}]}) + "\n\ndata: [DONE]\n\n"
            kind = "text/event-stream"
        else:
            # Unless a test set up an answer, a plain request gets "no".
            plain = reply_for(body)
            out = json.dumps({"choices": [{"message": {"content": "no" if plain == "done" else plain}}]})
            kind = "application/json"
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(out.encode())))
        self.end_headers()
        self.wfile.write(out.encode())

    def log_message(self, *args):
        pass


def start(port=8765):
    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
