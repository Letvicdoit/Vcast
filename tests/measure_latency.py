#!/usr/bin/env python3
"""Measures OBS -> TV stream latency ("glass to decoded frame").

OBS must be running with obs-websocket on port 4455 (no password) and Vcast
sharing its stream (cast to a TV or press Start link). The script adds a full
canvas black and white colour source, flips the white one on and off, and
times how long each flip takes to show up in frames decoded from
http://127.0.0.1:<port>/stream.ts by ffmpeg in low-delay mode. The result
includes OBS rendering and encoding, the TS muxer, the HTTP stream and
ffmpeg's decoding (a TV adds its own buffering on top).

    tests/measure_latency.py [port] [flips]
"""
import statistics
import subprocess
import sys
import threading
import time

import obsws_python as obs

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8090
FLIPS = int(sys.argv[2]) if len(sys.argv) > 2 else 10
W, H = 32, 18

ws = obs.ReqClient(host="127.0.0.1", port=4455, timeout=5)
scene = ws.get_current_program_scene().current_program_scene_name
video = ws.get_video_settings()
cw, ch = video.base_width, video.base_height
items = {}
for name, color in (("latency-black", 0xFF000000), ("latency-white", 0xFFFFFFFF)):
    try:
        ws.remove_input(name)
        time.sleep(0.3)
    except Exception:
        pass
    r = ws.create_input(scene, name, "color_source_v3", {"color": color, "width": cw, "height": ch}, True)
    items[name] = r.scene_item_id
white = items["latency-white"]
ws.set_scene_item_enabled(scene, white, False)

frames = []  # (arrival time, mean luma)
lock = threading.Lock()
ff = subprocess.Popen(
    ["ffmpeg", "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay", "-probesize", "32",
     "-analyzeduration", "0", "-threads", "1", "-i", f"http://127.0.0.1:{PORT}/stream.ts",
     "-an", "-fps_mode", "passthrough", "-vf", f"scale={W}:{H},format=gray", "-f", "rawvideo", "-"],
    stdout=subprocess.PIPE)


def reader():
    size = W * H
    while True:
        buf = ff.stdout.read(size)
        if len(buf) < size:
            return
        with lock:
            frames.append((time.monotonic(), sum(buf) / size))


threading.Thread(target=reader, daemon=True).start()


def wait_for(bright, since, timeout=10.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with lock:
            for t, luma in frames:
                if t >= since and (luma > 128) == bright:
                    return t
        time.sleep(0.002)
    return None


if wait_for(False, 0, 15) is None:
    sys.exit("no frames from the stream")
time.sleep(2)
results = []
for i in range(FLIPS):
    for bright in (True, False):
        t0 = time.monotonic()
        ws.set_scene_item_enabled(scene, white, bright)
        t1 = wait_for(bright, t0)
        if t1 is None:
            print("flip lost")
            continue
        results.append((t1 - t0) * 1000)
        time.sleep(0.6)

ff.kill()
for name in items:
    ws.remove_input(name)
if results:
    print("latency ms: min %.0f  median %.0f  max %.0f  (n=%d)" % (
        min(results), statistics.median(results), max(results), len(results)))
