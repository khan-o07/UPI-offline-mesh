"""Exercise a new local simulator process with disposable in-memory accounts."""
import json
import os
import re
import tempfile
import subprocess
import time
from decimal import Decimal
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def api(path, payload=None):
    data = None if payload is None else json.dumps(payload).encode()
    request = Request(base + "/api/" + path, data, {"Content-Type": "application/json"})
    with urlopen(request, timeout=10) as response:
        return json.load(response, parse_float=Decimal)


def balances():
    return {a["accountName"]: a["balance"] for a in api("accounts")}


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Run without Python optimization so assertions are active")
    jar, = Path("target").glob("upi-offline-mesh-*.jar")
    # Let the OS assign the port so a running demo cannot receive these writes.
    with tempfile.TemporaryFile() as log:
        app = subprocess.Popen(["java", "-jar", str(jar), "--server.port=0",
                                "--server.address=127.0.0.1"], stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(120):
                if app.poll() is not None:
                    raise RuntimeError("Server exited during startup")
                output = os.pread(log.fileno(), 1000000, 0).decode(errors="replace")
                match = re.search(r"Tomcat started on port (\d+)", output)
                if match:
                    base = "http://127.0.0.1:" + match[1]
                    break
                time.sleep(0.5)
            else:
                raise TimeoutError("Server did not start")

            with urlopen(base, timeout=10) as page:
                assert b"Virtual devices" in page.read()
            before = balances()
            for amount in (0, -1, 0.001):
                try:
                    api("demo/send", dict(sender="bob", receiver="alice", amount=amount))
                except HTTPError as error:
                    assert error.code == 400
                else:
                    raise AssertionError("Invalid amount accepted")
            assert not any(d["packetCount"] for d in api("mesh/state"))
            api("demo/send", dict(sender="bob", receiver="alice", amount=12.50))
            assert [d["id"] for d in api("mesh/state") if d["packetCount"]] == ["phone-bob"]
            assert not api("mesh/flush", {})["uploads"]
            assert api("mesh/gossip", {})["newDeliveries"] == 4
            assert api("mesh/gossip", {})["newDeliveries"] == 0
            assert balances() == before
            for outcome in ("SETTLED", "DUPLICATE_DROPPED"):
                assert [u["outcome"] for u in api("mesh/flush", {})["uploads"]] == [outcome]
            api("mesh/reset", {})
            assert not any(d["packetCount"] for d in api("mesh/state"))
            before["bob"] -= Decimal("12.50")
            before["alice"] += Decimal("12.50")
            assert balances() == before
            assert len(api("transactions")) == 1
            print("PASS validation, origin, gossip, deferred settlement, replay and reset")
        except Exception:
            log.seek(0)
            print(log.read().decode(errors="replace")[-4000:])
            raise
        finally:
            app.terminate()
            try:
                app.wait(timeout=10)
            except subprocess.TimeoutExpired:
                app.kill()
                app.wait()
