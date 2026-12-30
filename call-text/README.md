# call-text

Writes Tamil call recordings down in English on our own server: TinyASR (Tamil) and IndicTrans2 (English), both free for business use.

It is a container of its own beside the CRM. The CRM asks it once a minute whether it is there. While it is, it writes the
calls down, one at a time; what it cannot do goes to Groq, if that has a key. Without it everything is as before.

- Start or update: `bash start.sh` on the server. No change to `docker-compose.yml` or `.env`.
- Switch off: `docker stop call-text`. On again: `docker start call-text`.
- What it does: `docker logs --tail 20 call-text`
- Limits: 2 processors, 2 GB of memory, one recording at a time, 60 minutes of work for one recording. No port is open to the internet.
