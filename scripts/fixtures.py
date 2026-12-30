#!/usr/bin/env python3
"""Synthetic lecture fixtures with known ground truth (computer-generated, not real footage).

usage: fixtures.py OUTDIR NAME[:seconds] [NAME[:seconds]...]
Each fixture is written as OUTDIR/NAME.mp4 plus OUTDIR/NAME.json (OCR ground-truth boxes).
"""
import io, json, math, os, random, subprocess, sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from PIL import Image, ImageDraw, ImageFont

FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BLACK, BLUE, RED, GREEN = (22, 24, 30), (28, 52, 170), (188, 30, 42), (20, 110, 60)


def font(px):
    return ImageFont.truetype(FONT, px)


def mathimg(expr, px, color):
    fig = plt.figure(figsize=(0.01, 0.01), dpi=100)
    fig.text(0, 0, f"${expr}$", fontsize=px * 0.72, color=[c / 255 for c in color])
    buf = io.BytesIO()
    fig.savefig(buf, format="png", dpi=100, bbox_inches="tight", transparent=True, pad_inches=0.02)
    plt.close(fig)
    return Image.open(buf).convert("RGBA")


def board_layers(w, h, small=False):
    """Returns (background, [writing items (image, x, y)], ocr truth)."""
    s = h / 1080.0
    bg = Image.new("RGB", (w, h), (232, 234, 232))
    d = ImageDraw.Draw(bg)
    # uneven classroom lighting
    grad = np.linspace(1.0, 0.9, w)[None, :, None] * np.linspace(1.0, 0.95, h)[:, None, None]
    bg = Image.fromarray((np.asarray(bg) * grad).astype(np.uint8))
    d = ImageDraw.Draw(bg)
    d.rectangle([30 * s, 30 * s, w - 30 * s, h - 30 * s], outline=(150, 152, 156), width=max(2, int(8 * s)))
    items, truth = [], []

    def text(x, y, msg, px, color, ocr=False):
        f = font(max(8, int(px * s)))
        box = f.getbbox(msg)
        im = Image.new("RGBA", (box[2] + 4, box[3] + 4), (0, 0, 0, 0))
        ImageDraw.Draw(im).text((0, 0), msg, font=f, fill=color + (255,))
        items.append((im, int(x * s), int(y * s)))
        if ocr:
            truth.append({"box": [int(x * s) - 4, int(y * s) - 4, int(x * s) + im.width + 4,
                                  int(y * s) + im.height + 4], "text": msg, "px": max(8, int(px * s))})

    def math_(x, y, expr, px, color):
        im = mathimg(expr, max(8, int(px * s)), color)
        items.append((im, int(x * s), int(y * s)))

    text(80, 62, "Lecture 12  -  Integrals and Matrices", 46, BLACK)
    math_(90, 160, r"\int_{0}^{\pi/2} \frac{\sin^{2}x}{1+\cos x}\,dx \;=\; \frac{\pi}{2}-1", 40, BLUE)
    math_(90, 290, r"\sqrt{x^{2}-4x+4}=\left|x-2\right| \qquad e^{-i\theta}=\cos\theta-i\sin\theta", 30, BLACK)
    math_(90, 370, r"\lim_{n\to\infty}\left(1+\frac{1}{n}\right)^{n}=e \qquad \sum_{k=1}^{n}k^{3}=\left[\frac{n(n+1)}{2}\right]^{2}", 26, RED)
    math_(90, 470, r"a_{n+1}=a_{n}-\frac{f(a_{n})}{f^{\prime}(a_{n})} \quad x_{1,2}=\frac{-b\pm\sqrt{b^{2}-4ac}}{2a}", 22, BLACK)
    # matrix with small signed entries
    mx, my = 90, 560
    rows = ["  3  -1   0.5", " -7   2  -4  ", "  1,5 -8   6 "]
    for i, row in enumerate(["3   -1   0.5", "-7    2   -4", "1.5  -8    6"]):
        text(mx + 24, my + i * 34, row, 24, BLACK, ocr=True)
    for x in (mx + 4, mx + 230):
        items.append((_line(4, int(110 * s), BLACK), int(x * s), int((my - 2) * s)))
    for i, (msg, px, color) in enumerate([
            ("x = 0.03125   y = -17.904   z = +6.2e-3", 24, BLUE),
            ("A = 4708.125  B = -3827.66  C = 909.01", 20, BLACK),
            ("179812  614043  407658  908721  331570", 17, RED),
            ("814366  647051  589373  702911  701549", 15, BLUE),
            ("923940  118205  556473  202718  864135", 13, BLACK),
            ("1/8 + 3/64 = 11/64    -5/12 - 7/18 = -29/36", 14, BLACK),
    ]):
        text(90, 700 + i * 50, msg, px, color, ocr=True)
    if small:
        for i in range(8):
            text(1000, 560 + i * 26, "%06d  -%05d  +%04d,%02d" % (
                (i * 76543 + 12345) % 999999, (i * 3571 + 4242) % 99999, (i * 911 + 77) % 9999, i * 13 % 100),
                11 + i % 3, [BLACK, BLUE, RED][i % 3], ocr=True)
    # thin geometry
    g = Image.new("RGBA", (int(520 * s), int(420 * s)), (0, 0, 0, 0))
    gd = ImageDraw.Draw(g)
    lw = max(1, int(2 * s))
    gd.polygon([(40 * s, 360 * s), (460 * s, 360 * s), (300 * s, 60 * s)], outline=BLACK + (255,), width=lw)
    gd.ellipse([150 * s, 180 * s, 370 * s, 400 * s], outline=BLUE + (255,), width=lw)
    for k in range(0, 420, 14):
        gd.line([(300 * s, (60 + k) * s), (300 * s, (66 + k) * s)], fill=RED + (255,), width=1)
    for p, lab in [((12, 362), "A"), ((466, 362), "B"), ((302, 30), "C")]:
        gd.text((p[0] * s, p[1] * s), lab, font=font(int(22 * s)), fill=BLACK + (255,))
    items.append((g, int(1330 * s), int(150 * s)))
    return bg, items, truth


def _line(w, h, color):
    return Image.new("RGBA", (w, max(1, h)), color + (255,))


def teacher(s, t):
    im = Image.new("RGBA", (int(330 * s), int(620 * s)), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle([60 * s, 190 * s, 270 * s, 620 * s], radius=int(60 * s), fill=(58, 70, 96, 255))
    d.ellipse([100 * s, 40 * s, 230 * s, 200 * s], fill=(186, 140, 112, 255))
    d.pieslice([96 * s, 30 * s, 234 * s, 150 * s], 180, 360, fill=(40, 30, 26, 255))
    blink = (t % 3.1) < 0.12
    for x in (135, 190):
        d.ellipse([x * s, 108 * s, (x + 12) * s, (110 if blink else 120) * s], fill=(30, 20, 20, 255))
    mouth = 6 + 9 * abs(math.sin(t * 7.3)) * (0.4 + 0.6 * abs(math.sin(t * 1.7)))
    d.ellipse([145 * s, 150 * s, 188 * s, (150 + mouth) * s], fill=(120, 40, 44, 255))
    for k in range(9):
        d.line([(80 * s, (230 + 38 * k) * s), (250 * s, (244 + 38 * k) * s)], fill=(78, 92, 122, 255), width=int(3 * s))
    ang = math.sin(t * 1.3) * 60
    d.line([(90 * s, 260 * s), ((10 + ang * 0.2) * s, (330 - abs(ang)) * s)], fill=(58, 70, 96, 255), width=int(44 * s))
    return im


def encode(path, w, h, fps, frames, vf=None, vcodec=None, audio="mono", duration=None, extra=None):
    ac = 1 if audio == "mono" else 2
    sync = "0.6*sin(2*PI*880*t)*lt(mod(t\\,2)\\,0.1)+0.04*sin(2*PI*(180+60*sin(2*PI*3*t))*t)"
    aexpr = sync if ac == 1 else f"{sync}|{sync.replace('880', '1320')}"
    cmd = ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{w}x{h}",
           "-r", str(fps), "-i", "pipe:0", "-f", "lavfi", "-i",
           f"aevalsrc={aexpr}:s=48000:d={duration}", "-map", "0:v", "-map", "1:a"]
    if vf:
        cmd += ["-vf", vf]
    cmd += vcodec or ["-c:v", "libx264", "-preset", "fast", "-b:v", "14M", "-maxrate", "18M",
                      "-bufsize", "18M", "-g", str(fps)]
    cmd += ["-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k" if ac == 2 else "96k",
            "-movflags", "+faststart"] + (extra or []) + [path]
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    for f in frames:
        p.stdin.write(f)
    p.stdin.close()
    if p.wait():
        sys.exit(f"ffmpeg failed for {path}")


def board_frames(w, h, fps, seconds, small=False, noise=1.6, move=True, seed=1):
    bg, items, truth = board_layers(w, h, small)
    s = h / 1080.0
    rng = np.random.default_rng(seed)
    noises = [rng.normal(0, noise, (h + 16, w + 16, 1)).astype(np.int16) for _ in range(12)] if noise else []
    # the board is mostly written at start; the last third of items appear over the first 60 % of time
    early = int(len(items) * 0.65)
    base = bg.copy()
    for im, x, y in items[:early]:
        base.paste(im, (x, y), im)

    def gen():
        current, shown = base.copy(), early
        total = int(round(seconds * fps))
        step = seconds * 0.6 / max(1, len(items) - early)
        r = random.Random(seed)
        for n in range(total):
            t = n / fps
            while shown < len(items) and t > (shown - early + 1) * step:
                im, x, y = items[shown]
                current.paste(im, (x, y), im)
                shown += 1
            frame = current
            if move:
                frame = current.copy()
                tx = int((1560 + 90 * math.sin(t * 0.45)) * s)
                ty = int((500 + 12 * math.sin(t * 1.1)) * s)
                person = teacher(s, t)
                frame.paste(person, (tx, ty), person)
            a = np.asarray(frame, dtype=np.int16)
            if noise:
                nz = noises[n % 12]
                dx, dy = r.randrange(16), r.randrange(16)
                a = a + nz[dy:dy + h, dx:dx + w]
            flash = (t % 2.0) < 0.1
            a = np.clip(a, 0, 255).astype(np.uint8)
            if flash:
                a[int(40 * s):int(64 * s), w - int(72 * s):w - int(48 * s)] = (255, 0, 0)
            yield a.tobytes()
    return gen(), truth


def screen_frames(w, h, fps, seconds):
    lines = ["def integrate(f, a, b, n=%d):" % 1000, "    h = (b - a) / n",
             "    s = 0.5 * (f(a) + f(b))  # trapezoid", "    for i in range(1, n):",
             "        s += f(a + i * h)", "    return s * h", ""]
    lines = (lines + ["value_%02d = %.6f   # x^%d - %d/%d" % (i, math.sin(i) * 100, i % 7, i, i + 3)
                      for i in range(40)])
    f = font(int(h / 54))
    lh = int(h / 40)
    truth = []

    def page(offset):
        im = Image.new("RGB", (w, h), (250, 250, 252))
        d = ImageDraw.Draw(im)
        d.rectangle([0, 0, w, lh * 2], fill=(40, 44, 58))
        d.text((24, lh // 2), "Problem set 3 - numerical integration", font=f, fill=(235, 235, 240))
        for i in range(0, 34):
            y = lh * (3 + i) - offset
            if y < lh * 2 or y > h:
                continue
            d.text((30, y), "%3d" % (i + 1), font=f, fill=(150, 150, 160))
            d.text((100, y), lines[i % len(lines)], font=f, fill=(25, 30, 60))
        return im

    for i in range(8):
        y = lh * (3 + 8 + i)
        truth.append({"box": [96, y - 2, 100 + int(f.getlength(lines[8 + i])) + 8, y + lh - 2],
                      "text": lines[8 + i], "px": int(h / 54)})

    def gen():
        cache = {}
        for n in range(int(seconds * fps)):
            t = n / fps
            offset = 0 if t < seconds * 0.7 else int(min(1.0, (t - seconds * 0.7) / 3) * lh * 6)
            if offset not in cache:
                cache[offset] = page(offset)
            im = cache[offset].copy()
            d = ImageDraw.Draw(im)
            cx, cy = w * 0.6 + 200 * math.sin(t * 0.8), h * 0.5 + 100 * math.cos(t * 0.5)
            d.polygon([(cx, cy), (cx + 16, cy + 18), (cx + 6, cy + 18), (cx, cy + 26)], fill=(0, 0, 0))
            yield im.tobytes()
    return gen(), truth


def motion_frames(w, h, fps, seconds):
    rng = np.random.default_rng(7)
    tex = np.asarray(Image.fromarray(rng.integers(0, 255, (h // 8, w // 4, 3), dtype=np.uint8))
                     .resize((w * 2, h), Image.BICUBIC)).astype(np.int16)

    def gen():
        for n in range(int(seconds * fps)):
            t = n / fps
            off = int(t * 320) % w
            a = tex[:, off:off + w].copy()
            im = Image.fromarray(np.clip(a, 0, 255).astype(np.uint8))
            d = ImageDraw.Draw(im)
            for k in range(14):
                x = (k * 211 + t * (90 + 23 * k)) % w
                y = h / 2 + (h / 3) * math.sin(t * (1 + k * 0.13) + k)
                d.ellipse([x, y, x + 90, y + 90], fill=((k * 47) % 255, (k * 91) % 255, (k * 137) % 255))
            yield im.tobytes()
    return gen(), []


def make(out, spec):
    name, _, wanted = spec.partition(":")
    seconds = float(wanted) if wanted else None
    path = os.path.join(out, name + ".mp4")
    truth = []
    if name == "board":            # 1080p30 camera-like whiteboard, mono
        fr, truth = board_frames(1920, 1080, 30, seconds or 60)
        encode(path, 1920, 1080, 30, fr, duration=seconds or 60)
    elif name == "smalltext":      # 1080p30 very small writing, stereo
        fr, truth = board_frames(1920, 1080, 30, 30, small=True, seed=3)
        encode(path, 1920, 1080, 30, fr, duration=seconds or 30, audio="stereo")
    elif name == "screen":         # screen recording
        fr, truth = screen_frames(1920, 1080, 30, seconds or 30)
        encode(path, 1920, 1080, 30, fr, duration=seconds or 30, vcodec=["-c:v", "libx264", "-preset", "fast", "-b:v", "6M"])
    elif name == "motion720":
        fr, truth = motion_frames(1280, 720, 30, seconds or 20)
        encode(path, 1280, 720, 30, fr, duration=seconds or 20, audio="stereo",
               vcodec=["-c:v", "libx264", "-preset", "fast", "-b:v", "10M"])
    elif name == "board720":
        fr, truth = board_frames(1280, 720, 30, seconds or 30)
        encode(path, 1280, 720, 30, fr, duration=seconds or 30,
               vcodec=["-c:v", "libx264", "-preset", "fast", "-b:v", "8M"])
    elif name == "board4k":
        fr, truth = board_frames(3840, 2160, 30, seconds or 10)
        encode(path, 3840, 2160, 30, fr, duration=seconds or 10,
               vcodec=["-c:v", "libx264", "-preset", "veryfast", "-b:v", "45M"])
    elif name == "board60":
        fr, truth = board_frames(1920, 1080, 60, seconds or 20)
        encode(path, 1920, 1080, 60, fr, duration=seconds or 20,
               vcodec=["-c:v", "libx264", "-preset", "veryfast", "-b:v", "20M"])
    elif name == "vfr":            # variable frame rate 1080p
        fr, truth = board_frames(1920, 1080, 30, seconds or 30)
        encode(path, 1920, 1080, 30, fr, duration=seconds or 30,
               vf="select='if(lt(mod(t\\,6)\\,3)\\,1\\,not(mod(n\\,3)))'",
               extra=["-fps_mode", "vfr"])
    elif name == "compact":        # already efficiently compressed
        fr, truth = board_frames(1280, 720, 30, 30, noise=0)
        encode(path, 1280, 720, 30, fr, duration=seconds or 30,
               vcodec=["-c:v", "libx264", "-preset", "veryslow", "-crf", "27", "-g", "300"])
    elif name == "short":          # tiny clip for the lossless mode
        fr, truth = board_frames(640, 360, 30, seconds or 2)
        encode(path, 640, 360, 30, fr, duration=seconds or 2,
               vcodec=["-c:v", "libx264", "-preset", "fast", "-crf", "20"])
    elif name == "portrait":       # phone held upright: stored sideways with a rotation flag
        fr, truth = board_frames(1280, 720, 30, seconds or 8)
        encode(path + ".flat.mp4", 1280, 720, 30, fr, duration=seconds or 8,
               vcodec=["-c:v", "libx264", "-preset", "fast", "-b:v", "8M"])
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-display_rotation:v:0", "90", "-i",
                        path + ".flat.mp4", "-c", "copy", path], check=True)
        os.remove(path + ".flat.mp4")
    elif name == "ac3":            # audio that MP4 players need converted
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
                        f"testsrc2=s=640x360:r=30:d={seconds or 6}", "-f", "lavfi", "-i",
                        f"sine=f=440:d={seconds or 6}", "-c:v", "libx264", "-preset", "fast", "-b:v", "4M",
                        "-pix_fmt", "yuv420p", "-c:a", "ac3", "-b:a", "192k", path], check=True)
    elif name == "hdr":            # 10-bit HLG, as recent phones record
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
                        f"testsrc2=s=1280x720:r=30:d={seconds or 4}", "-vf", "format=yuv420p10le",
                        "-c:v", "libx265", "-preset", "fast", "-b:v", "8M", "-x265-params",
                        "colorprim=bt2020:transfer=arib-std-b67:colormatrix=bt2020nc:log-level=error",
                        "-color_primaries", "bt2020", "-color_trc", "arib-std-b67", "-colorspace",
                        "bt2020nc", "-tag:v", "hvc1", path], check=True)
    else:
        sys.exit("unknown fixture " + name)
    with open(os.path.join(out, name + ".json"), "w") as record:
        json.dump(truth, record, indent=1)
    print(name, os.path.getsize(path))


if __name__ == "__main__":
    os.makedirs(sys.argv[1], exist_ok=True)
    for n in sys.argv[2:]:
        make(sys.argv[1], n)
