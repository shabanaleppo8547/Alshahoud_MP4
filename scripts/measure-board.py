#!/usr/bin/env python3
"""Measure decoded board details and synthetic A/V sync markers."""
import array
import json
import subprocess
import sys
import tempfile
from pathlib import Path

WORDS = "12.345 678.901 234.567 890.123 179812 614043 407658 908721 331570 002956 814366 647051 589373 702911 701549 923940".split()


def run(*argv):
    return subprocess.run(argv, check=True, stdout=subprocess.PIPE).stdout


def ffmpeg(path, *options):
    return run("ffmpeg", "-v", "error", "-threads", "2", "-i", str(path), *options)


def ffprobe(path, *options):
    return json.loads(run("ffprobe", "-v", "error", *options, "-of", "json", str(path)))


def rising(flags, positions):
    return [pos for index, (flag, pos) in enumerate(zip(flags, positions))
            if flag and (index == 0 or not flags[index - 1])]


def inspect(path):
    info = ffprobe(path, "-show_streams", "-show_format")
    video = next(s for s in info["streams"] if s["codec_type"] == "video")
    audio = next((s for s in info["streams"] if s["codec_type"] == "audio"), None)
    with tempfile.TemporaryDirectory(prefix="lecture-ocr-") as tmp:
        frame = Path(tmp) / "board.png"
        ffmpeg(path, "-ss", "1", "-vf",
               "crop=iw*0.58:ih*0.17:iw*0.072:ih*0.481,scale=1920:-2",
               "-frames:v", "1", "-y", str(frame))
        ocr = run("tesseract", str(frame), "stdout", "-l", "eng", "--psm", "6").decode()
    signal = ffmpeg(path, "-vf", "crop=iw*0.016:ih*0.023:iw*0.919:ih*0.080,scale=1:1,format=rgb24",
                    "-map", "0:v:0", "-pix_fmt", "rgb24", "-threads", "1", "-fps_mode",
                    "passthrough", "-f", "rawvideo", "pipe:1")
    frames = ffprobe(path, "-select_streams", "v:0", "-show_frames",
                     "-show_entries", "frame=best_effort_timestamp_time")["frames"]
    timestamps = [float(frame["best_effort_timestamp_time"]) for frame in frames]
    assert len(signal) == 3 * len(timestamps)
    red_flags = [r > 150 and r > g + 50 and r > b + 40
                 for r, g, b in zip(signal[::3], signal[1::3], signal[2::3])]
    flashes = rising(red_flags, timestamps)
    audio_events = []
    if audio:
        origin = float(audio.get("start_time", 0))
        samples = array.array("h", ffmpeg(path, "-map", "0:a:0", "-ac", "1", "-ar", "8000",
                                         "-f", "s16le", "pipe:1"))
        blocks = range(0, len(samples), 80)
        peaks = [max(map(abs, samples[index:index + 80])) > 2000 for index in blocks]
        audio_events = rising(peaks, [origin + index / 8000 for index in blocks])
    shifts = [round((min(audio_events, key=lambda a: abs(a - v)) - v) * 1000, 1)
              for v in flashes] if audio_events else []
    return {
        "file": str(path), "size": int(info["format"]["size"]),
        "duration_seconds": float(info["format"]["duration"]),
        "width": video["width"], "height": video["height"],
        "video_codec": video["codec_name"], "fps": video["avg_frame_rate"],
        "audio_codec": audio["codec_name"] if audio else None,
        "ocr_hits": sum(word in ocr for word in WORDS), "ocr_total": len(WORDS),
        "ocr_text": ocr.strip(), "flash_times": flashes, "pip_times": audio_events,
        "audio_minus_flash_ms": shifts,
    }


if __name__ == "__main__":
    print(json.dumps([inspect(path) for path in sys.argv[1:]], indent=2, ensure_ascii=False))
