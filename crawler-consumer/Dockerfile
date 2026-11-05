FROM python:3.12-slim
WORKDIR /app
# Use a local HTTPS mirror for both Debian packages and security updates.
# Override the mirror URLs with --build-arg when building outside China.
ARG DEBIAN_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/debian
ARG DEBIAN_SECURITY_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/debian-security
RUN sed -E -i \
        -e "s#https?://deb\.debian\.org/debian-security/?([[:space:]]|$)#${DEBIAN_SECURITY_MIRROR}\1#g" \
        -e "s#https?://security\.debian\.org/debian-security/?([[:space:]]|$)#${DEBIAN_SECURITY_MIRROR}\1#g" \
        -e "s#https?://deb\.debian\.org/debian/?([[:space:]]|$)#${DEBIAN_MIRROR}\1#g" \
        /etc/apt/sources.list.d/debian.sources \
    && printf '%s\n' 'Acquire::Retries "5";' 'Acquire::http::Timeout "30";' 'Acquire::https::Timeout "30";' \
        > /etc/apt/apt.conf.d/80-network-retries \
    && apt-get -o APT::Update::Error-Mode=any update \
    && apt-get install -y --no-install-recommends \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*
COPY crawler-consumer/requirements.txt .
ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple
RUN pip install --no-cache-dir -r requirements.txt --prefer-binary --index-url "${PIP_INDEX_URL}"
COPY crawler-consumer/config.py crawler-consumer/main.py ./
COPY crawler-consumer/consumers/ consumers/
COPY crawler-consumer/crawlers/ crawlers/
COPY crawler-consumer/db/ db/
ENV PYTHONUNBUFFERED=1 PYTHONIOENCODING=utf-8 PYTHONDONTWRITEBYTECODE=1
CMD ["python", "main.py"]
