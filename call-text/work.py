"""One recording: reads its address from stdin, prints {"tamil": ..., "english": ...}, a line per sentence.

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
import unicodedata
from urllib.parse import urlsplit

MAX_BYTES = 60 * 1024 * 1024
MAX_SECONDS = 65 * 60
THREADS = 2
RATE = 16000
PART = 8 * RATE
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


def sound(file):
    """The recording in small pieces, quiet voices made louder. Never the whole call in memory."""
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
                        graph.add("dynaudnorm", "f=250:g=15:m=30"),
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


def parts(pieces):
    """The same sound in parts of 3 to 8 seconds, each cut where it is quietest.

    TinyASR leaves out whole sentences when a loud and a quiet voice, or two languages, follow each other in one part.
    """
    import numpy

    step = RATE // 100
    rest = numpy.zeros(0, "float32")
    for piece in pieces:
        rest = numpy.concatenate((rest, piece))
        while len(rest) > PART:
            first = PART * 4 // 10 // step * step
            loud = numpy.add.reduceat(rest[first:PART] ** 2, numpy.arange(0, PART - first, step))
            quiet = numpy.convolve(loud, numpy.ones(25), "valid").argmin() + 12
            cut = first + int(quiet) * step
            yield rest[:cut].copy()
            rest = rest[cut:]
    if len(rest):
        yield rest.copy()


def hear(pieces):
    """The words with their times."""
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
    words, heard = [], 0
    for part in parts(pieces):
        start = heard / RATE
        heard += len(part)
        if heard > MAX_SECONDS * RATE:
            raise BadFile("too long")
        file = lib.tinyasr_file_new(model, b"ta", 0, problem, 512)
        if not file:
            raise RuntimeError(problem.value.decode(errors="replace"))
        lib.tinyasr_file_push(file, part.ctypes.data, len(part))
        lib.tinyasr_file_finish(file)
        while ready := lib.tinyasr_file_next(file):
            for word in json.loads(ready):
                words.append({"text": word["text"], "start": start + word["start"], "end": start + word["end"]})
        lib.tinyasr_file_free(file)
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


def to_devanagari(text):
    """IndicTrans2 reads every Indian language in Devanagari letters."""
    return "".join(chr(ord(c) - 0x0B80 + 0x0900) if 0x0B80 <= ord(c) <= 0x0BFF else c for c in unicodedata.normalize("NFC", text))


def english(lines):
    import ctranslate2
    import sentencepiece

    if not lines:
        return []
    source = sentencepiece.SentencePieceProcessor(model_file=f"{MODELS}/en/model.SRC")
    target = sentencepiece.SentencePieceProcessor(model_file=f"{MODELS}/en/model.TGT")
    translator = ctranslate2.Translator(f"{MODELS}/en", device="cpu", compute_type="int8", inter_threads=1, intra_threads=THREADS)
    pieces = [["tam_Taml", "eng_Latn", *source.encode(to_devanagari(line), out_type=str)[:200]] for line in lines]
    done = translator.translate_batch(pieces, beam_size=4, max_batch_size=8, max_decoding_length=160, no_repeat_ngram_size=5)
    return [re.sub(r"\s+([,.?!])", r"\1", target.decode(one.hypotheses[0])).strip() for one in done]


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
            tamil = sentences(hear(sound(file)))
        result = {"tamil": "\n".join(tamil), "english": "\n".join(line for line in english(tamil) if line)}
    except BadFile as e:
        result = {"problem": str(e)}
    json.dump(result, sys.stdout)


if __name__ == "__main__":
    main()
