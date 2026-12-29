"""PocketCam receiver for Windows. OBS Studio provides the virtual camera driver."""
import http.client
import io
import ipaddress
import re
import threading
import time
import tkinter as tk
from contextlib import closing
from queue import Empty, Queue

import numpy as np
from PIL import Image, ImageTk
import pyvirtualcam


class SetupError(Exception):
    pass


def parse_link(value):
    value = "".join(value.split())
    match = re.fullmatch(r"(?:http://)?([0-9.]+):8080/([0-9a-f]{10})(?:/video)?/?", value)
    if not match:
        raise ValueError("Enter the full link shown on your phone.")
    host = ipaddress.IPv4Address(match[1])
    if not host.is_private or host.is_loopback or host.is_unspecified:
        raise ValueError("Use your phone’s local Wi-Fi address.")
    return str(host), "/" + match[2] + "/video"


def read_frame(response, angle):
    if response.readline(80) != b"--frame\r\n":
        raise OSError("Stream ended")
    headers = http.client.parse_headers(response)
    size = int(headers.get("Content-Length", "0"))
    if not 0 < size <= 8_000_000:
        raise ValueError("Invalid frame size")
    data = response.read(size)
    if len(data) != size or response.read(2) != b"\r\n":
        raise OSError("Incomplete frame")
    with Image.open(io.BytesIO(data), formats=["JPEG"]) as jpeg:
        if jpeg.width * jpeg.height > 9_000_000:
            raise ValueError("Unexpected resolution")
        image = jpeg.convert("RGB")
    if angle:
        image = image.transpose({90: Image.Transpose.ROTATE_270,
                                 180: Image.Transpose.ROTATE_180,
                                 270: Image.Transpose.ROTATE_90}[angle])
    return image


def forward(response, stopped, report, camera_factory=pyvirtualcam.Camera):
    if response.status == 404:
        raise SetupError("Link expired. Enter the current link from the phone.")
    if response.status == 503:
        raise SetupError("Camera busy. Close other viewers and try again.")
    if response.status != 200:
        raise SetupError("Check the link and restart sharing on your phone.")
    angle = int(response.getheader("X-Rotation", "0"))
    fps = int(response.getheader("X-FPS", "15"))
    if angle not in (0, 90, 180, 270) or fps not in (15, 24):
        raise SetupError("Unexpected stream settings.")
    frame = read_frame(response, angle)
    if stopped.is_set():
        return
    try:
        device = camera_factory(width=frame.width, height=frame.height, fps=fps,
                                fmt=pyvirtualcam.PixelFormat.RGB, backend="obs")
    except (RuntimeError, ValueError) as error:
        raise SetupError("Install OBS Studio and close other virtual camera senders.") from error
    with device as camera:
        report("status", f"Live   •   {frame.width} × {frame.height}   •   {camera.device}")
        next_preview = 0
        while not stopped.is_set():
            camera.send(np.asarray(frame))
            now = time.monotonic()
            if now >= next_preview:
                frame.thumbnail((480, 270))
                report("preview", frame)
                next_preview = now + 0.15
            if not stopped.is_set():
                frame = read_frame(response, angle)


def receive(host, path, stopped, report):
    message = "Disconnected"
    try:
        while not stopped.is_set():
            try:
                with closing(http.client.HTTPConnection(host, 8080, timeout=4)) as conn:
                    conn.request("GET", path)
                    with conn.getresponse() as response:
                        forward(response, stopped, report)
            except (OSError, http.client.HTTPException):
                report("status", "Reconnecting… Check Wi-Fi and the phone link.")
                report("preview", None)
                stopped.wait(2)
    except SetupError as error:
        message = str(error)
    except Exception as error:
        message = f"Receiver error: {error}"
    finally:
        report("done", "Disconnected" if stopped.is_set() else message)


class Receiver:
    def __init__(self, root):
        self.root = root
        root.title("PocketCam   /   Windows")
        root.configure(bg="#0b1326")
        root.resizable(False, False)
        self.events = Queue()
        self.stopped = None
        self.status = tk.StringVar(value="Ready to connect")
        for text, font, color in [
                ("PocketCam", ("Segoe UI", 22, "bold"), "white"),
                ("WINDOWS RECEIVER", ("Segoe UI", 9, "bold"), "#86efdb")]:
            tk.Label(root, text=text, font=font, bg="#0b1326", fg=color).pack(anchor="w", padx=24)
        stage = tk.Frame(root, bg="#050c19", width=480, height=270)
        stage.pack(padx=24, pady=14)
        stage.pack_propagate(False)
        self.preview = tk.Label(stage, bg="#050c19", fg="#a6b8cf", text="Camera preview",
                                font=("Segoe UI", 13))
        self.preview.pack(expand=True)
        tk.Label(root, text="Phone link", bg="#0b1326", fg="white",
                 font=("Segoe UI", 10)).pack(anchor="w", padx=24)
        self.link = tk.Entry(root, bg="#1c2a43", fg="white", insertbackground="white",
                             relief="flat", font=("Consolas", 13))
        self.link.pack(fill="x", padx=24, ipady=8, pady=6)
        self.link.focus_set()
        self.link.bind("<Return>", lambda _: self.toggle())
        self.action = tk.Button(root, text="Connect camera", bg="#86efdb", fg="#0b1326",
                                font=("Segoe UI", 12, "bold"), relief="flat", command=self.toggle)
        self.action.pack(fill="x", padx=24, pady=6, ipady=4)
        tk.Label(root, textvariable=self.status, wraplength=480, bg="#0b1326", fg="#86efdb",
                 font=("Segoe UI", 10)).pack(pady=5)
        tk.Label(root, text="Discord   /   Voice & Video   /   OBS Virtual Camera",
                 bg="#0b1326", fg="#a6b8cf", font=("Segoe UI", 10)).pack(pady=(0, 16))
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.poll()

    def toggle(self):
        if self.stopped:
            self.stopped.set()
            self.action.configure(state="disabled")
            self.status.set("Disconnecting…")
            return
        try:
            host, path = parse_link(self.link.get())
        except ValueError as error:
            self.status.set(str(error))
            return
        self.stopped = threading.Event()
        self.status.set("Connecting…")
        self.action.configure(text="Disconnect", bg="#ffb5bd")
        self.link.configure(state="readonly")
        threading.Thread(target=receive, daemon=True,
                         args=(host, path, self.stopped, self.report)).start()

    def report(self, event, value):
        self.events.put((event, value))

    def poll(self):
        try:
            while True:
                event, value = self.events.get_nowait()
                if event == "done":
                    self.stopped = None
                    self.action.configure(state="normal", text="Connect camera", bg="#86efdb")
                    self.link.configure(state="normal")
                    self.preview.configure(image="")
                    self.status.set(value)
                elif event == "preview":
                    photo = ImageTk.PhotoImage(value) if value else ""
                    self.preview.configure(image=photo)
                    self.preview.photo = photo
                else:
                    self.status.set(value)
        except Empty:
            self.root.after(50, self.poll)

    def close(self):
        if self.stopped:
            self.stopped.set()
        self.root.destroy()


if __name__ == "__main__":
    window = tk.Tk()
    Receiver(window)
    window.mainloop()
