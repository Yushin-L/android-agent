"""The owner browser reaches the private callback over loopback or a forwarded port."""
from freehand_host.accounts import Accounts


class DeviceLogin:
    def __init__(self):
        self.accounts = Accounts()

    def status(self, start=False, logout=False):
        if logout:
            revoked = self.accounts.logout()
            return dict(self.accounts.status(), revoked=revoked)
        if start and self.accounts.status()["state"] != "connected":
            self.accounts.cancel()
            self.accounts.start()
        return self.accounts.status()
