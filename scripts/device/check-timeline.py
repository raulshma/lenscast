#!/usr/bin/env python3
"""Check a LensCast camera's event jumps and decode a frame over HTTP."""
import argparse
import json
import subprocess
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check(base, day, minimum):
    query = "?" + urlencode({"day": day}) if day else ""
    with urlopen(base + "/api/recordings/sessions" + query, timeout=15) as response:
        data = json.load(response)
    require("markers" in data, "Camera does not expose event timeline metadata")
    start, end = data["dayStartMs"], data["dayEndMs"]
    require(start < end, "Invalid camera day")
    sessions = {s["mediaId"]: s for s in data["sessions"] if s.get("mediaId")}
    seen, probed, playable = set(), set(), 0
    for event in data["markers"]:
        require(event["id"] not in seen, "Duplicate marker")
        seen.add(event["id"])
        time = event["timestampMs"]
        require(start <= time < end, "Marker outside camera day")
        if event["status"] != "ready":
            continue
        session = sessions[event["mediaId"]]
        offset = event["offsetMs"]
        require(session["playbackStartMs"] + offset == time, "Incorrect offset")
        require(offset >= 0 and time < session["endMs"], "Jump outside segment")
        playable += 1
        if playable > minimum:
            continue
        url = base + "/api/media/" + quote(event["mediaId"], safe="")
        with urlopen(Request(url, headers={"Range": "bytes=0-31"}), timeout=15) as response:
            require(response.status == 206 and len(response.read(33)) == 32,
                    "Media server did not honor range request")
        if url not in probed:
            probe = subprocess.run([
                "ffprobe", "-v", "error", "-show_entries", "stream=codec_type,duration",
                "-of", "json", url,
            ], check=True, capture_output=True, timeout=45)
            tracks = json.loads(probe.stdout)["streams"]
            video = next(track for track in tracks if track["codec_type"] == "video")
            duration = float(video["duration"]) * 1000
            span = session["endMs"] - session["playbackStartMs"]
            require(abs(span - duration) < 1000, "Coverage differs from video by over a second")
            if session.get("hasAudio") is not None:
                audio = any(track["codec_type"] == "audio" for track in tracks)
                require(session["hasAudio"] == audio, "Audio coverage differs from file")
            probed.add(url)
        result = subprocess.run([
            "ffmpeg", "-nostdin", "-v", "error", "-ss", f"{offset / 1000:.3f}",
            "-i", url, "-map", "0:v:0", "-frames:v", "1", "-vf", "scale=1:1",
            "-pix_fmt", "rgb24", "-f", "rawvideo", "pipe:1",
        ], check=True, capture_output=True, timeout=45)
        require(len(result.stdout) == 3, "No frame at event offset")
    print(f"{len(sessions)} recordings, {len(seen)} markers, {playable} playable")
    require(playable >= minimum, f"Expected at least {minimum} playable markers")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", help="Unauthenticated dev camera URL through adb forward")
    parser.add_argument("--day", help="Camera-local YYYY-MM-DD")
    parser.add_argument("--minimum", type=int, default=1, help="Number of event jumps to decode")
    args = parser.parse_args()
    if args.minimum < 1:
        parser.error("--minimum must be positive")
    check(args.base.rstrip("/"), args.day, args.minimum)
