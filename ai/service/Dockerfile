# Fortis private AI service (FastAPI: analyzers + the four Groq agents, ADR 0004) for Railway (ADR 0019).
# Private: it gets no public domain; the backend reaches it on Railway's private network and every call
# carries X-Fortis-Service-Token (fail closed when FORTIS_AI_SERVICE_TOKEN is unset).
#   docker build -f ai/service/Dockerfile .
FROM python:3.15-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /app
COPY ai/service/pyproject.toml ai/service/README.md ./
COPY ai/service/fortis_ai fortis_ai
RUN pip install ".[agents,api]"
RUN useradd --system --uid 10001 fortis
USER fortis
EXPOSE 8001
# One dual-stack socket on $PORT (IPv6 for Railway's private network, IPv4 too): fortis_ai/api/serve.py.
CMD ["python", "-m", "fortis_ai.api.serve"]
