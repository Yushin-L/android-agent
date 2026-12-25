FROM ubuntu:24.04 AS preview-runtime
ARG TARGETARCH
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends python3 ca-certificates git bubblewrap curl libreoffice-writer libreoffice-impress poppler-utils python3-openpyxl python3-defusedxml python3-markdown-it fonts-noto-cjk && rm -rf /var/lib/apt/lists/*
RUN case "$TARGETARCH" in arm64) arch=aarch64; sha=85d17b51b96badadafd4a1f890c0d182a44d3100ff1a9f41c9235bf901f4cdd8;; amd64) arch=x86_64; sha=9283dd9ecd3182ddb50eeba9a2f26d2d23b5386e39defb081e52a3706916e65d;; *) exit 1;; esac && curl -fsSL --retry 3 "https://github.com/edwardkim/rhwp/releases/download/v0.9.1/rhwp-v0.9.1-linux-$arch.tar.gz" -o /tmp/rhwp.tar.gz && echo "$sha  /tmp/rhwp.tar.gz" | sha256sum -c - && tar xzf /tmp/rhwp.tar.gz -C /usr/local/share && ln -s /usr/local/share/rhwp/rhwp /usr/local/bin/rhwp && rm /tmp/rhwp.tar.gz
FROM preview-runtime
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends python3-cryptography tzdata && rm -rf /var/lib/apt/lists/*
WORKDIR /opt/shared
COPY schedule_chat.py schedule_files.py schedules.py skill_repository.py calendar_authority.py browser_access.py browser_documents.py browser_tool.py activity.py library.py file_sync.py preview_worker.py preview.py github_login.py phone_tool.py device_login.py server.py store.py terminal.py ubuntu.py ./
COPY freehand_host ./freehand_host
COPY web ./web
ENV HOME=/state/home FREEHAND_HOME=/state/home/.freehand PYTHONDONTWRITEBYTECODE=1
USER 1000:1000
ENTRYPOINT ["python3","server.py","--data","/state/data"]
