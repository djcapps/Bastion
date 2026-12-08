FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    OPENBLAS_NUM_THREADS=1 \
    BASTION_STUDIO_DATA=/data \
    BASTION_STUDIO_PORT=9843

RUN apt-get update && apt-get install -y --no-install-recommends \
      fonts-dejavu-core \
      libglib2.0-0 \
      libgl1 \
    && rm -rf /var/lib/apt/lists/*

# Create isolated unprivileged user for sandboxed baking
RUN useradd -m -u 10001 bastion
WORKDIR /app

COPY requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r /app/requirements.txt

COPY baker.py server.py CascadiaMono.ttf /app/
ENV BASTION_FONT=/app/CascadiaMono.ttf
RUN mkdir -p /data/characters && chown -R bastion:bastion /data /app

USER bastion
EXPOSE 9843

CMD ["python", "/app/server.py"]
