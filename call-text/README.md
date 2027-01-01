# call-text

Writes Tamil call recordings down in Tamil on our own server, with TinyASR (free for business use). The CRM then has Groq make
it English: only the text goes there, not the recording. So it needs `GROQ_API_KEY`.

It is a container of its own beside the CRM. The CRM asks it once a minute whether it is there. While it is, it writes the
calls down, one at a time. A recording it cannot do goes to Groq as a whole, and so do all of them when it is not there.

Before the texts it measures how loud each recording is (`/wave`, a few seconds for a call). The player in the CRM draws its wave
from that; without it the player shows a plain line.

- Start or update: `bash start.sh` on the server. No change to `docker-compose.yml` or `.env`.
- Switch off: `docker stop call-text`. On again: `docker start call-text`.
- What it does: `docker logs --tail 20 call-text`
- Limits: 2 processors, 1 GB of memory, one recording at a time, 60 minutes of work for one recording. No port is open to the internet.
