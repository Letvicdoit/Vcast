#!/usr/bin/env python3
"""Helper for tests/tv_browser_test.js: adds/removes a full-canvas white colour source in
OBS's current scene and shows/hides it (obs-websocket on 127.0.0.1:4455, no password)."""
import sys
import obsws_python as obs

ws = obs.ReqClient(host="127.0.0.1", port=4455, timeout=5)
scene = ws.get_current_program_scene().current_program_scene_name
name = "latency-white"
cmd = sys.argv[1]
if cmd == "setup":
    v = ws.get_video_settings()
    try:
        ws.create_input(scene, name, "color_source_v3",
                        {"color": 0xFFFFFFFF, "width": v.base_width, "height": v.base_height}, False)
    except obs.error.OBSSDKRequestError:  # left over from an earlier run: reuse it
        pass
    item = ws.get_scene_item_id(scene, name).scene_item_id
    ws.set_scene_item_enabled(scene, item, False)
elif cmd in ("on", "off"):
    item = ws.get_scene_item_id(scene, name).scene_item_id
    ws.set_scene_item_enabled(scene, item, cmd == "on")
elif cmd == "cleanup":
    try:
        ws.remove_input(name)
    except obs.error.OBSSDKRequestError:
        pass
