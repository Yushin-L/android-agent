"""CONNECT relay. Resolve once, connect to a public address, and relay TLS bytes."""
import ipaddress
import re
import selectors
import socket
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


# Local public ingress addresses excluded from the general browser egress rule.
# The one exception also requires the matching TLS SNI in live.yaml.
SITE_HOST = "anxious.pseudo-lab.com"
SITE_IP = "168.107.63.17"
LOCAL_PUBLIC_IPS = {SITE_IP, "140.245.79.96"}


def permitted(host, ip):
    address = ipaddress.ip_address(ip)
    if ip in LOCAL_PUBLIC_IPS:
        return ip == SITE_IP and host.lower() == SITE_HOST
    return address.is_global and not address.is_multicast


class Proxy(BaseHTTPRequestHandler):
    timeout = 8
    def log_message(self, *args):
        pass

    def do_CONNECT(self):
        match = re.fullmatch(r"([A-Za-z0-9.-]{1,253}):443", self.path)
        if not match:
            return self.send_error(403)
        try:
            addresses = socket.getaddrinfo(match[1], 443, socket.AF_INET, socket.SOCK_STREAM)
            ips = [entry[4][0] for entry in addresses]
            if not ips or any(not permitted(match[1], ip) for ip in ips):
                return self.send_error(403)
            remote = socket.create_connection((ips[0], 443), timeout=8)
        except OSError:
            return self.send_error(502)
        with remote, selectors.DefaultSelector() as sel:
            self.send_response(200)
            self.end_headers()
            sel.register(remote, selectors.EVENT_READ, self.connection)
            sel.register(self.connection, selectors.EVENT_READ, remote)
            try:
                while ready := sel.select(90):
                    for event, _ in ready:
                        block = event.fileobj.recv(65536)
                        if not block:
                            return
                        event.data.sendall(block)
            except OSError:
                return


if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', 8792), Proxy).serve_forever()
