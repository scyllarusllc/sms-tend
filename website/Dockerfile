# SMS Tend website. Used by ../compose.yaml (with Caddy for HTTPS); see ../docs/self-hosting.md.
# The CSS and front-end libraries are committed, so the image needs Python only.
FROM python:3.13-slim

ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 \
    SMS_TEND_DB=/data/sms-tend.sqlite3 SMS_TEND_FORWARDED_ALLOW_IPS=*

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt \
 && useradd --system --uid 10001 --home /app smstend \
 && mkdir /data && chown smstend /data
COPY app ./app
COPY scripts ./scripts
COPY cli.py ./

USER smstend
VOLUME /data
EXPOSE 8120
HEALTHCHECK --interval=30s --timeout=5s CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8120/login', timeout=4)"
CMD ["python", "cli.py", "serve", "--host", "0.0.0.0", "--port", "8120"]
