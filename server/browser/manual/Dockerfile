FROM ghcr.io/m1k1o/neko/google-chrome:3.2.0@sha256:0609ca9ec35a2745a189b3b4934ea609f71feb12a1a67c33df65f556599c7a7f AS desktop
USER root
RUN apt-get update && apt-get install -y --no-install-recommends tigervnc-standalone-server x11-utils xauth && rm -rf /var/lib/apt/lists/*
COPY policies.json /etc/opt/chrome/policies/managed/policies.json
COPY desktop.sh /opt/manual/desktop.sh
USER 1000:1000
ENV HOME=/home/neko DISPLAY=:1
ENTRYPOINT ["/bin/sh","/opt/manual/desktop.sh"]

FROM python:3.13-slim-bookworm AS viewer
RUN apt-get update && apt-get install -y --no-install-recommends python3-aiohttp novnc && rm -rf /var/lib/apt/lists/*
COPY viewer.py /opt/manual/viewer.py
USER 65534:65534
ENTRYPOINT ["/usr/bin/python3","/opt/manual/viewer.py"]
