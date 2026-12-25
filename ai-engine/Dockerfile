FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app.py .
COPY services ./services
RUN useradd --system --create-home --uid 1001 sentinel \
 && mkdir /data && chown sentinel /data
# Embedding cache for similar-incident retrieval; mount a volume here to keep it across restarts
ENV EMBEDDING_CACHE_PATH=/data/embeddings.json
USER sentinel
EXPOSE 5000
HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=5 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:5000/health', timeout=3)" || exit 1
# Analyses take several seconds (LLM call): threads keep one slow request from blocking the rest.
CMD ["gunicorn", "--bind", "0.0.0.0:5000", "--workers", "1", "--threads", "8", "--timeout", "90", "app:app"]
