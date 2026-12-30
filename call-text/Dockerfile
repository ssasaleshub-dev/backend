# Writes Tamil call recordings down in Tamil, on our own server. Runs beside the CRM, never inside it.
# TinyASR (Apache-2.0) hears the Tamil. Every file is fixed by its checksum.

FROM scratch AS models
ADD --checksum=sha256:650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853 https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/ta-te-kn-ml.tzf.gz /ta.tzf.gz
ADD --checksum=sha256:4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13 https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/silero_vad.onnx.gz /vad.onnx.gz

FROM rust:1.92-slim-bookworm AS ear
ADD tinyasr-c2e03f26.tar.gz /src
WORKDIR /src
RUN nice -n 19 cargo rustc --release --lib --crate-type cdylib --features c-api

FROM python:3.12-slim-bookworm AS unpacked
COPY --from=models / /models
RUN gunzip /models/*.gz && chmod -R a=rX /models

FROM python:3.12-slim-bookworm
RUN pip install --no-cache-dir --only-binary=:all: numpy==2.6.0 av==19.1.0
COPY --from=unpacked /models /models
COPY --from=ear /src/target/release/libtinyasr.so /app/
COPY --chmod=644 server.py work.py /app/
USER nobody
EXPOSE 8000
HEALTHCHECK --interval=60s --timeout=5s CMD ["python", "-c", "import urllib.request as u; u.urlopen('http://127.0.0.1:8000/health', timeout=4)"]
CMD ["python", "-u", "/app/server.py"]
