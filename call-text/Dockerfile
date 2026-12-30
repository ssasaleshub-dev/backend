# Writes Tamil call recordings down in English, on our own server. Runs beside the CRM, never inside it.
# TinyASR (Apache-2.0) hears the Tamil, IndicTrans2 (MIT) makes it English. Every file is fixed by its checksum.

FROM scratch AS models
ADD --checksum=sha256:650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853 https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/ta-te-kn-ml.tzf.gz /ta.tzf.gz
ADD --checksum=sha256:4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13 https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/silero_vad.onnx.gz /vad.onnx.gz
ADD --checksum=sha256:10874b31f398169314575b99a04560b6d8944fba1c7a0d96eb89f7676bf08979 https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/config.json /en/config.json
ADD --checksum=sha256:a88c1c56918d267c4003279b2b3d4ed47f7e18a859d38ebb8491da6c422e4de8 https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/model.bin /en/model.bin
ADD --checksum=sha256:26d1ba4b6e918bef2bdccf1e0370130a3d641d30f7a945898a00f56043a9d8ad https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/source_vocabulary.json /en/source_vocabulary.json
ADD --checksum=sha256:debadde275c3afb460bf97913d02959537a4e24350376b93f1cba878e3661453 https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/target_vocabulary.json /en/target_vocabulary.json
ADD --checksum=sha256:ac9257c8e76b8b607705b959cc3d075656ea33032f7a974e467b8941df6e98d4 https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/vocab/model.SRC /en/model.SRC
ADD --checksum=sha256:3cedc5cbcc740369b76201942a0f096fec7287fee039b55bdb956f301235b914 https://huggingface.co/adalat-ai/ct2-rotary-indictrans2-indic-en-dist-200M/resolve/524aade4f724dccbc6cd5ffb5e3c5c832a2baee4/indic-en-200m-ct2/ctranslate2_model/vocab/model.TGT /en/model.TGT

FROM rust:1.92-slim-bookworm AS ear
ADD tinyasr-c2e03f26.tar.gz /src
WORKDIR /src
RUN nice -n 19 cargo rustc --release --lib --crate-type cdylib --features c-api

FROM python:3.12-slim-bookworm AS unpacked
COPY --from=models / /models
RUN gunzip /models/*.gz && chmod -R a=rX /models

FROM python:3.12-slim-bookworm
RUN pip install --no-cache-dir --only-binary=:all: ctranslate2==4.9.5 sentencepiece==0.2.3 numpy==2.6.0 av==19.1.0
COPY --from=unpacked /models /models
COPY --from=ear /src/target/release/libtinyasr.so /app/
COPY --chmod=644 server.py work.py /app/
USER nobody
EXPOSE 8000
HEALTHCHECK --interval=60s --timeout=5s CMD ["python", "-c", "import urllib.request as u; u.urlopen('http://127.0.0.1:8000/health', timeout=4)"]
CMD ["python", "-u", "/app/server.py"]
