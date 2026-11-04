FROM python:3.12-slim

WORKDIR /app

# Use TLS and retry transient proxy/CDN failures when fetching Debian packages.
RUN sed -i 's|http://deb.debian.org|https://deb.debian.org|g' /etc/apt/sources.list.d/debian.sources \
    && printf '%s\n' 'Acquire::Retries "5";' 'Acquire::http::Timeout "30";' 'Acquire::https::Timeout "30";' \
        > /etc/apt/apt.conf.d/80-network-retries \
    && apt-get -o APT::Update::Error-Mode=any update \
    && apt-get install -y --no-install-recommends \
    ca-certificates gcc libxml2-dev libxslt-dev \
    && rm -rf /var/lib/apt/lists/*

# Python deps
COPY crawler-consumer/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt \
    --prefer-binary

# Consumer code
COPY crawler-consumer/config.py .
COPY crawler-consumer/main.py .
COPY crawler-consumer/consumers/ consumers/
COPY crawler-consumer/crawlers/ crawlers/
COPY crawler-consumer/db/ db/

# Scrapy project (subprocess target)
COPY crawler-service/app/crawler/ecommerce_spider/ scrapy_app/

# Override scrapy path for Docker
ENV SCRAPY_PROJECT_PATH=/app/scrapy_app
ENV PYTHONUNBUFFERED=1 PYTHONIOENCODING=utf-8 PYTHONDONTWRITEBYTECODE=1

RUN PYTHONPATH=/app/scrapy_app python -m ecommerce_spider.check_runtime

CMD ["python", "main.py"]
