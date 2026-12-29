import http.client
from pathlib import Path
import subprocess
import sys
import threading

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows"))
import pocketcam

assert pocketcam.parse_link("http://192.168.1.5:8080/\nabc1234567") == (
    "192.168.1.5", "/abc1234567/video")
for invalid in ("https://example.com", "127.0.0.1:8080/0123456789", "192.168.1.5:8080/"):
    try:
        pocketcam.parse_link(invalid)
        raise AssertionError(invalid)
    except ValueError:
        pass

stop = threading.Event()


class MockDriver:
    device = "mock camera"

    def __init__(self, width, height, fps, fmt, backend):
        assert (width, height, fps, backend) == (360, 640, 24, "obs")
        self.count = 0

    def __enter__(self):
        return self

    def __exit__(self, *args):
        assert self.count == 10

    def send(self, pixels):
        assert pixels.shape == (640, 360, 3)
        assert pixels.flags.c_contiguous
        self.count += 1
        if self.count == 10:
            stop.set()


with subprocess.Popen(["java", "-cp", "build/tests", "local.pocketcam.Feed"],
                      stdout=subprocess.PIPE, text=True) as server:
    try:
        port, path = server.stdout.readline().split()
        conn = http.client.HTTPConnection("127.0.0.1", int(port), timeout=4)
        conn.request("GET", path + "/video")
        with conn.getresponse() as response:
            pocketcam.forward(response, stop, lambda *args: None, MockDriver)
        assert stop.is_set()
        assert server.wait(timeout=3) == 0
    finally:
        if server.poll() is None:
            server.terminate()
print("Receiver integration passed")
