"""One recording: reads its address from stdin, prints {"tamil": ...}, a line per sentence.

As "work.py wave" it prints {"wave": ...} instead: how loud the recording is, for the CRM to draw.

A process of its own for every recording: whatever goes wrong here ends here, and all memory is given back afterwards.
"""

import ctypes
import http.client
import ipaddress
import json
import os
import re
import sys
import tempfile
from urllib.parse import urlsplit

MAX_BYTES = 60 * 1024 * 1024
MAX_SECONDS = 65 * 60
THREADS = 2
RATE = 16000
PART = 8 * RATE
PAD = RATE // 2
WAVE_PER_SECOND = 10
WAVE_SIGNS = "0123456789abcdefghijklmnopqrstuvwxyz"
MODELS = "/models"
SOUND = "aac,amr,flac,matroska,webm,mov,mp4,m4a,3gp,3g2,mj2,mp3,ogg,wav"


class BadFile(Exception):
    """Trying again does not help."""


def download(url, target):
    """Only from the internet: staff phones tell the CRM these addresses, and nothing on our own network may be read."""
    part = urlsplit(url)
    if part.scheme != "https" or not part.hostname:
        raise BadFile("address")
    link = http.client.HTTPSConnection(part.hostname, part.port or 443, timeout=30)
    try:
        link.connect()
        if not ipaddress.ip_address(link.sock.getpeername()[0]).is_global:
            raise BadFile("address")
        path = (part.path or "/") + (f"?{part.query}" if part.query else "")
        link.request("GET", path, headers={"User-Agent": "Mozilla/5.0 (call-text)"})
        answer = link.getresponse()
        if answer.status in (404, 410):
            raise BadFile("gone")
        if answer.status != 200:
            raise OSError(f"download answered {answer.status}")
        size = 0
        while block := answer.read(256 * 1024):
            size += len(block)
            if size > MAX_BYTES:
                raise BadFile("too big")
            target.write(block)
        if size == 0 or answer.length:
            raise OSError("download not complete")
        target.seek(0)
    finally:
        link.close()


def sound(file, louder=True):
    """The recording in small pieces, quiet voices made louder if wanted. Never the whole call in memory."""
    import av

    try:
        with av.open(file, options={"format_whitelist": SOUND}) as recording:
            if not recording.streams.audio:
                raise BadFile("no sound")
            stream = recording.streams.audio[0]
            graph = None
            for frame in recording.decode(stream):
                frame.pts = None
                if graph is None:
                    graph = av.filter.Graph()
                    steps = [
                        graph.add_abuffer(
                            sample_rate=frame.sample_rate, format=frame.format.name, layout=frame.layout.name, time_base=stream.time_base
                        ),
                        graph.add("aresample", str(RATE)),
                        graph.add("aformat", f"sample_fmts=flt:channel_layouts=mono:sample_rates={RATE}"),
                        *([graph.add("dynaudnorm", "f=500:g=31:m=8:p=0.7")] if louder else []),
                        graph.add("aformat", f"sample_fmts=flt:channel_layouts=mono:sample_rates={RATE}"),
                        graph.add("abuffersink"),
                    ]
                    graph.link_nodes(*steps).configure()
                graph.push(frame)
                yield from pulled(graph)
            if graph is not None:
                graph.push(None)
                yield from pulled(graph)
    except av.error.InvalidDataError as e:
        raise BadFile("not a recording") from e


def pulled(graph):
    import av

    while True:
        try:
            yield graph.pull().to_ndarray().reshape(-1)
        except (av.error.BlockingIOError, av.error.EOFError):
            return


def wave(pieces):
    """One sign for every tenth of a second: 0 is silence, z as loud as the loud voices of this call."""
    import numpy

    step = RATE // WAVE_PER_SECOND
    rest, loud = numpy.zeros(0, "float32"), []
    for piece in pieces:
        rest = numpy.concatenate((rest, piece))
        whole = len(rest) // step
        if whole:
            loud.extend(numpy.sqrt((rest[: whole * step].reshape(whole, step) ** 2).mean(axis=1)))
            rest = rest[whole * step :]
        if len(loud) > MAX_SECONDS * WAVE_PER_SECOND:
            raise BadFile("too long")
    if not loud:
        raise BadFile("no sound")
    decibels = 20 * numpy.log10(numpy.maximum(loud, 1e-6))
    top = max(numpy.percentile(decibels, 95), -60)
    levels = numpy.clip((decibels - top + 35) / 35, 0, 1) * (len(WAVE_SIGNS) - 1)
    return "".join(WAVE_SIGNS[round(level)] for level in levels.tolist())


def quietest(sound, first, last):
    """The middle of the quietest quarter of a second between these places."""
    import numpy

    step = RATE // 100
    loud = numpy.add.reduceat(sound[first:last] ** 2, numpy.arange(0, last - first, step))
    return first + (int(numpy.convolve(loud, numpy.ones(25), "valid").argmin()) + 12) * step


def parts(pieces):
    """The same sound in parts of 3 to 8 seconds, each cut where it is quietest."""
    import numpy

    rest = numpy.zeros(0, "float32")
    for piece in pieces:
        rest = numpy.concatenate((rest, piece))
        while len(rest) > PART:
            cut = quietest(rest, PART * 4 // 10, PART)
            yield rest[:cut].copy()
            rest = rest[cut:]
    if len(rest):
        yield rest.copy()


def hear(pieces):
    """The words with their times."""
    import numpy

    lib = ctypes.CDLL("/app/libtinyasr.so")
    for name, result, takes in (
        ("load_file", ctypes.c_void_p, [ctypes.c_char_p, ctypes.c_char_p, ctypes.c_char_p, ctypes.c_size_t]),
        ("set_threads", None, [ctypes.c_void_p, ctypes.c_uint32]),
        ("file_new", ctypes.c_void_p, [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_uint32, ctypes.c_char_p, ctypes.c_size_t]),
        ("file_push", None, [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t]),
        ("file_next", ctypes.c_char_p, [ctypes.c_void_p]),
        ("file_finish", None, [ctypes.c_void_p]),
        ("file_free", None, [ctypes.c_void_p]),
        ("free", None, [ctypes.c_void_p]),
    ):
        function = getattr(lib, "tinyasr_" + name)
        function.restype, function.argtypes = result, takes
    problem = ctypes.create_string_buffer(512)
    model = lib.tinyasr_load_file(f"{MODELS}/ta.tzf".encode(), f"{MODELS}/vad.onnx".encode(), problem, 512)
    if not model:
        raise RuntimeError(problem.value.decode(errors="replace"))
    lib.tinyasr_set_threads(model, THREADS)

    def words_in(part):
        """With a little silence around it, which TinyASR hears better."""
        padded = numpy.zeros(len(part) + 2 * PAD, "float32")
        padded[PAD : PAD + len(part)] = part
        file = lib.tinyasr_file_new(model, b"ta", 0, problem, 512)
        if not file:
            raise RuntimeError(problem.value.decode(errors="replace"))
        lib.tinyasr_file_push(file, padded.ctypes.data, len(padded))
        lib.tinyasr_file_finish(file)
        found = []
        while ready := lib.tinyasr_file_next(file):
            found.extend(json.loads(ready))
        lib.tinyasr_file_free(file)
        return [(max(0.0, w["start"] - PAD / RATE), max(0.0, w["end"] - PAD / RATE), w["text"]) for w in found]

    def every_word(part, start, depth=0):
        """TinyASR leaves out speech when two people follow each other closely. What has sound but no words is heard again alone."""
        if len(part) < 0.6 * RATE or (depth and float(numpy.mean(part**2)) < 3e-5):
            return []
        found = words_in(part)
        if not found:
            if len(part) < 2 * RATE or depth > 3:
                return []
            cut = quietest(part, len(part) * 3 // 10, len(part) * 7 // 10)
            return every_word(part[:cut], start, depth + 1) + every_word(part[cut:], start + cut / RATE, depth + 1)
        words, until = [], 0.0
        for begin, end, text in [*found, (len(part) / RATE, 0.0, None)]:
            if begin - until > 1.5 and depth < 4:
                gap = part[int(until * RATE) : int(begin * RATE)]
                words += every_word(gap, start + until, depth + 2)
            if text is not None:
                words.append({"text": text, "start": start + begin, "end": start + end})
            until = max(until, end)
        return words

    words, heard = [], 0
    for part in parts(pieces):
        start = heard / RATE
        heard += len(part)
        if heard > MAX_SECONDS * RATE:
            raise BadFile("too long")
        words += every_word(part, start)
    lib.tinyasr_free(model)
    return words


def sentences(words):
    """A line ends with its sentence, with a pause (often the other person answers) or when it gets long."""
    lines, line, end = [], [], 0.0
    for word in words:
        text = word["text"].strip()
        if not text:
            continue
        if line and (re.search(r"[.?!।]'?$", line[-1]) or word["start"] - end > 1.0 or len(line) >= 30):
            lines.append(" ".join(line))
            line = []
        line.append(text)
        end = word["end"]
    if line:
        lines.append(" ".join(line))
    return [re.sub(r"\s*\.'\s*\.?$", ".", line) for line in lines]


def main():
    try:  # when memory runs out, the system ends this process first
        with open("/proc/self/oom_score_adj", "w") as score:
            score.write("1000")
    except OSError:
        pass
    os.nice(19)
    url = sys.stdin.readline().strip()
    try:
        with tempfile.TemporaryFile() as file:
            download(url, file)
            if sys.argv[1:] == ["wave"]:
                result = {"wave": wave(sound(file, louder=False))}
            else:
                result = {"tamil": "\n".join(sentences(hear(sound(file))))}
    except BadFile as e:
        result = {"problem": str(e)}
    json.dump(result, sys.stdout)


if __name__ == "__main__":
    main()
