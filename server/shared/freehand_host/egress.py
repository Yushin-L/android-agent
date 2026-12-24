"""One private CONNECT socket per Ubuntu sandbox. Only public IPv4 destinations on port 443."""

import ipaddress
import os
import select
import socket
import socketserver
import tempfile
import threading


def relay(left, right):
    while True:
        ready, _, _ = select.select([left, right], [], [], 120)
        if not ready:
            return
        for source in ready:
            chunk = source.recv(65536)
            if not chunk:
                return
            (right if source is left else left).sendall(chunk)


def target(address, domains=None):
    host, port = address.rsplit(":", 1)
    if domains is not None and host.lower() not in domains:
        raise ValueError("Destination outside schedule permissions")
    if port != "443" or not host or len(host) > 253:
        raise ValueError()
    # Connect to the exact numeric address checked here, without a second DNS lookup.
    for _, _, _, _, peer in socket.getaddrinfo(host, 443, socket.AF_INET, socket.SOCK_STREAM):
        ip = ipaddress.ip_address(peer[0])
        if ip.is_global and not ip.is_multicast and not ip.is_reserved:
            return peer
    raise ValueError()


class Connect(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(10)
        try:
            data = bytearray()
            while not data.endswith(b"\r\n\r\n"):
                block = self.request.recv(4096)
                if not block or len(data) + len(block) > 16384:
                    return
                data.extend(block)
            method, addr, version = data.split(b"\r\n", 1)[0].decode("ascii").split()
            if method != "CONNECT" or version not in ("HTTP/1.0", "HTTP/1.1"):
                raise ValueError()
            remote = socket.socket()
            with remote:
                remote.settimeout(10)
                remote.connect(target(addr, self.server.domains))
                self.request.sendall(b"HTTP/1.1 200 Connection established\r\n\r\n")
                relay(self.request, remote)
        except (OSError, ValueError):
            try:
                self.request.sendall(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n")
            except OSError:
                pass


class Bridge(socketserver.BaseRequestHandler):
    def handle(self):
        try:
            with socket.socket(socket.AF_UNIX) as channel:
                channel.connect("/run/proxy/connect")
                relay(self.request, channel)
        except OSError:
            pass


class Proxy:
    def __init__(self, domains=None):
        self.temp = tempfile.TemporaryDirectory()
        self.server = socketserver.ThreadingUnixStreamServer(self.temp.name + "/connect", Connect)
        self.server.domains = domains
        self.server.daemon_threads = True
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.temp.cleanup()


if __name__ == "__main__":
    # This side runs in the private network and PID namespaces. It has no host network access.
    import sys

    listener = socketserver.ThreadingTCPServer(("127.0.0.1", 0), Bridge)
    endpoint = "http://127.0.0.1:" + str(listener.server_address[1])
    os.environ.update(HTTPS_PROXY=endpoint, https_proxy=endpoint)
    if not os.fork():
        listener.serve_forever()
    listener.server_close()
    os.execv(sys.argv[1], sys.argv[1:])
