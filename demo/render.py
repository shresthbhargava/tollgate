"""Turn a recorded run of demo.ps1 into a 1080p video.

Record a run (each line is saved with its time and colour):

    $env:TOLLGATE_DEMO_RECORD = "$PWD\\demo\\out\\run.jsonl"; .\\demo\\demo.ps1 -NoPause

Then render it, with an optional dashboard screenshot shown at the end:

    python demo/render.py demo/out/run.jsonl demo/out/tollgate-demo.mp4 --dashboard demo/out/grafana.png

Needs: pip install pillow imageio-ffmpeg

Timing is the run's own: a 2 s answer from Groq takes 2 s, a 16 ms cache hit is instant. Three things
are added: a reading pause after each scene (where the script waits for Enter), typing for the
questions, and the gateway restarts in the fallback scene are shortened to under a second.
"""

import argparse
import json
from dataclasses import dataclass

import imageio_ffmpeg
from PIL import Image, ImageDraw, ImageFont

W, H, FPS = 1920, 1080, 30
BG = (12, 12, 12)
BAR = (31, 31, 31)
MARGIN_X, TOP, LINE_H = 70, 120, 50
TYPE_CPS = 32          # characters per second when typing a question
CUT_TO = 0.8           # a gateway restart is shown as this many seconds
FONT_DIR = "C:/Windows/Fonts/"

COLORS = {  # Windows Terminal "Campbell", slightly brightened for video
    "Black": (12, 12, 12), "DarkBlue": (0, 55, 218), "DarkGreen": (19, 161, 14), "DarkCyan": (58, 150, 221),
    "DarkRed": (197, 15, 31), "DarkMagenta": (136, 23, 152), "DarkYellow": (193, 156, 0), "Gray": (204, 204, 204),
    "DarkGray": (130, 130, 130), "Blue": (59, 120, 255), "Green": (22, 198, 12), "Cyan": (97, 214, 214),
    "Red": (231, 72, 86), "Magenta": (214, 112, 214), "Yellow": (249, 241, 165), "White": (242, 242, 242),
}


@dataclass
class Op:
    at: float          # seconds into the video
    kind: str          # clear | line | type
    text: str = ""
    color: str = "Gray"
    duration: float = 0.0


def font(name, size):
    return ImageFont.truetype(FONT_DIR + name, size)


def build_ops(events, start):
    """Map the run's events onto the video's timeline."""
    ops, shift, cut_from = [], start, None
    scene_chars = 0
    for e in events:
        t, kind = e["t"], e["kind"]
        if kind == "cut-start":
            cut_from = t
            continue
        if kind == "cut-end":
            shift -= (t - cut_from) - CUT_TO
            cut_from = None
            continue
        at = t + shift
        if kind == "scene":
            ops.append(Op(at, "clear"))
            scene_chars = 0
        elif kind == "pause":
            # Time to read: longer for scenes with more text.
            shift += min(7.0, max(3.5, 2.5 + scene_chars * 0.012))
        elif kind == "line":
            for part in (e["text"].replace("\r", "").split("\n") or [""]):
                if part.startswith("   Q: "):
                    duration = len(part) / TYPE_CPS
                    ops.append(Op(at, "type", part, e["color"], duration))
                    shift += duration
                    at += duration
                else:
                    ops.append(Op(at, "line", part, e["color"]))
                scene_chars += len(part.strip())
    return ops, max(op.at + op.duration for op in ops)


def wrap(text, color, width):
    if len(text) <= width:
        return [(text, color)]
    lead = text[: len(text) - len(text.lstrip())]
    indent = lead + "   "
    rows, row = [], lead
    for word in text.lstrip().split(" "):
        candidate = f"{row} {word}" if row.strip() else row + word
        if len(candidate) > width and row.strip():
            rows.append(row)
            row = indent + word
        else:
            row = candidate
    rows.append(row)
    return [(r, color) for r in rows]


def terminal_frame(ops, now, fonts, label):
    lines, typing = [], False
    for op in ops:
        if op.at > now:
            break
        if op.kind == "clear":
            lines = []
        elif op.kind == "line":
            lines.append((op.text, op.color))
        else:
            done = min(1.0, (now - op.at) / op.duration) if op.duration else 1.0
            lines.append((op.text[: max(6, int(len(op.text) * done))], op.color))
            typing = done < 1.0
    # Trailing blank lines from Format-Table aren't worth the space.
    while len(lines) > 1 and not lines[-1][0].strip() and not lines[-2][0].strip():
        lines.pop()
    # Wrap long lines (answers) under their own indent, so the text can be big enough for phones.
    width = int((W - 2 * MARGIN_X) / fonts["mono"].getlength("M"))
    lines = [row for text, color in lines for row in wrap(text, color, width)]
    visible = (H - TOP - 40) // LINE_H
    lines = lines[-visible:]

    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, W, 56], fill=BAR)
    d.text((24, 28), "Windows PowerShell  -  Tollgate demo", font=fonts["ui"], fill=(210, 210, 210), anchor="lm")
    d.text((W - 24, 28), label, font=fonts["ui_small"], fill=(140, 140, 140), anchor="rm")

    y = TOP
    for text, color in lines:
        d.text((MARGIN_X, y), text, font=fonts["mono"], fill=COLORS.get(color, COLORS["Gray"]))
        y += LINE_H
    # Blinking block cursor: after the text being typed, otherwise on the next line.
    if int(now * 2) % 2 == 0 or typing:
        if typing and lines:
            x = MARGIN_X + fonts["mono"].getlength(lines[-1][0])
            cy = TOP + (len(lines) - 1) * LINE_H
        else:
            x, cy = MARGIN_X, TOP + len(lines) * LINE_H
        if cy < H - LINE_H:
            d.rectangle([x, cy + 6, x + 19, cy + LINE_H - 8], fill=(204, 204, 204))
    return img


def dashboard_frame(shot, progress, fonts, caption):
    zoom = 1.0 + 0.06 * progress  # slow push-in
    w, h = int(W / zoom), int(H / zoom)
    left, top = (W - w) // 2, int((H - h) * 0.2)
    img = shot.crop((left, top, left + w, top + h)).resize((W, H), Image.LANCZOS)
    band = Image.new("RGBA", (W, 96), (0, 0, 0, 200))
    img.paste(band, (0, H - 96), band)
    d = ImageDraw.Draw(img)
    d.text((W // 2, H - 48), caption, font=fonts["ui_big"], fill=(240, 240, 240), anchor="mm")
    return img


def end_frame(fonts, alpha):
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    c = lambda rgb: tuple(int(v * alpha + 12 * (1 - alpha)) for v in rgb)
    d.text((W // 2, H // 2 - 110), "Tollgate", font=fonts["title"], fill=c((97, 214, 214)), anchor="mm")
    d.text((W // 2, H // 2 - 10), "An LLM gateway in Java", font=fonts["ui_big"], fill=c((230, 230, 230)), anchor="mm")
    d.text((W // 2, H // 2 + 60),
           "Java 25  ·  Spring Boot 4  ·  PostgreSQL + pgvector  ·  Redis  ·  Kafka  ·  Prometheus  ·  Grafana",
           font=fonts["ui"], fill=c((160, 160, 160)), anchor="mm")
    d.text((W // 2, H // 2 + 150), "github.com/shresthbhargava/tollgate", font=fonts["ui_big"],
           fill=c((97, 214, 214)), anchor="mm")
    return img


def main():
    p = argparse.ArgumentParser()
    p.add_argument("run")
    p.add_argument("out")
    p.add_argument("--dashboard")
    p.add_argument("--dashboard-caption",
                   default="The Grafana dashboard: traffic, cache hit rate, latency per provider, spend per team")
    p.add_argument("--label", default="Real run, not a mock-up")
    a = p.parse_args()

    fonts = {
        "mono": font("CascadiaMono.ttf", 34), "ui": font("segoeui.ttf", 24),
        "ui_small": font("segoeui.ttf", 20), "ui_big": font("segoeuib.ttf", 36), "title": font("segoeuib.ttf", 110),
    }
    with open(a.run, encoding="utf-8") as f:
        events = [json.loads(line) for line in f if line.strip()]
    ops, last = build_ops(events, start=0.5)
    terminal_end = last + 3.0

    shot = Image.open(a.dashboard).convert("RGB").resize((W, H)) if a.dashboard else None
    dash_len = 8.0 if shot else 0.0
    end_len = 4.0
    total = terminal_end + dash_len + end_len

    writer = imageio_ffmpeg.write_frames(a.out, (W, H), fps=FPS, codec="libx264", pix_fmt_out="yuv420p", macro_block_size=1,
                                         output_params=["-crf", "20", "-preset", "medium", "-movflags", "+faststart"])
    writer.send(None)
    previous_key, previous = None, None
    for i in range(int(total * FPS)):
        now = i / FPS
        if now < terminal_end:
            # Only redraw when something changed: text, or the cursor blinking.
            key = (sum(1 for op in ops if op.at <= now), int(now * 2) % 2,
                   any(op.kind == "type" and op.at <= now < op.at + op.duration for op in ops) and round(now, 2))
            if key != previous_key:
                previous, previous_key = terminal_frame(ops, now, fonts, a.label), key
            frame = previous
        elif now < terminal_end + dash_len:
            progress = (now - terminal_end) / dash_len
            frame = dashboard_frame(shot, progress, fonts, a.dashboard_caption)
            if progress < 0.06:  # quick fade from the terminal
                frame = Image.blend(previous, frame, progress / 0.06)
        else:
            frame = end_frame(fonts, min(1.0, (now - terminal_end - dash_len) / 0.6))
        writer.send(frame.tobytes())
    writer.close()
    print(f"{a.out}: {total:.1f} s, {int(total * FPS)} frames")


if __name__ == "__main__":
    main()
