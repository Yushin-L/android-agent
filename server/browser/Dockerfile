FROM android-agent-browser-test:1.56.1 AS driver
FROM ghcr.io/m1k1o/neko/google-chrome:3.2.0@sha256:0609ca9ec35a2745a189b3b4934ea609f71feb12a1a67c33df65f556599c7a7f
USER root
RUN apt-get update && apt-get install -y --no-install-recommends xvfb xauth x11-utils && rm -rf /var/lib/apt/lists/*
COPY --from=driver /usr/bin/node /usr/local/bin/node
COPY --from=driver /opt/driver/node_modules /opt/room/node_modules
WORKDIR /opt/room
COPY transfers.cjs document-tab.cjs document.html controller.cjs page-tools.cjs room.cjs native-input.cjs desktop.sh egress.py cursor.py ./
COPY policies.json /etc/opt/chrome/policies/managed/policies.json
ENV HOME=/home/neko LANG=C.UTF-8 LC_ALL=C.UTF-8
USER 1000:1000
ENTRYPOINT ["/bin/sh","/opt/room/desktop.sh"]
