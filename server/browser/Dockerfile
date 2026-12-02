FROM android-agent-browser-test:1.56.1 AS driver
FROM ghcr.io/m1k1o/neko/chromium:3.2.0@sha256:270face8b8111e639744fb7bcdbbf0deed227900bb89d58b2f8adfc12af8c41e
COPY --from=driver /usr/bin/node /usr/local/bin/node
COPY --from=driver /opt/driver/node_modules /opt/room/node_modules
WORKDIR /opt/room
COPY controller.cjs room.cjs egress.py ./
COPY policies.json /etc/chromium/policies/managed/policies.json
ENV HOME=/tmp
USER 1000:1000
ENTRYPOINT ["/usr/local/bin/node","controller.cjs"]
