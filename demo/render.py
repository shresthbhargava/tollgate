"""Turn a recorded run of demo.ps1 into a 1080p video that anyone can follow.

Record a run (each line is saved with its time and colour):

    $env:TOLLGATE_DEMO_RECORD = "$PWD\\demo\\out\\run.jsonl"; .\\demo\\demo.ps1 -NoPause

Then render it, with an optional dashboard screenshot shown at the end:

    python demo/render.py demo/out/run.jsonl demo/out/tollgate-demo.mp4 --dashboard demo/out/grafana.png

Needs: pip install pillow imageio-ffmpeg

The video opens with two plain-language cards, then plays the run with a subtitle on each scene
saying what is happening. The terminal shows the run's real output with its real timing: a 2 s
answer takes 2 s. Added: reading time after each scene, typing for the questions, and the gateway
restarts in the fallback scene shortened to under a second. Numbers in the subtitles are read
from the run itself.
"""

import argparse
import json
import re
from dataclasses import dataclass

import imageio_ffmpeg
from PIL import Image, ImageDraw, ImageFont

W, H, FPS = 1920, 1080, 30
BG = (12, 12, 12)
BAR = (31, 31, 31)
CYAN, WHITE, DIM = (97, 214, 214), (240, 240, 240), (165, 165, 165)
MARGIN_X, TOP, LINE_H = 70, 100, 48
SUB_H = 200            # subtitle band at the bottom
TYPE_CPS = 28          # characters per second when typing a question
CUT_TO = 0.8           # a gateway restart is shown as this many seconds
READ_WPS = 2.6         # reading speed for subtitles, words per second
FONT_DIR = "C:/Windows/Fonts/"

COLORS = {  # Windows Terminal "Campbell", slightly brightened for video
    "DarkCyan": (58, 150, 221), "Gray": (204, 204, 204), "DarkGray": (130, 130, 130), "Green": (22, 198, 12),
    "Cyan": CYAN, "Red": (231, 72, 86), "Magenta": (214, 112, 214), "Yellow": (249, 241, 165), "White": (242, 242, 242),
}
RESULT = re.compile(r"^\s+(miss|exact|semantic|guard)\s+(.+?)\s+([\d,]+) ms")


@dataclass
class Op:
    at: float          # seconds into the video
    kind: str          # clear | line | type
    text: str = ""
    color: str = "Gray"
    duration: float = 0.0


# ---------------------------------------------------------------- what the viewer is told

def scene_values(events):
    """Numbers per scene, read from the run: time, provider, requests allowed and refused."""
    values, n = {}, 0
    for e in events:
        if e["kind"] == "scene":
            n += 1
            values[n] = {"ok": 0, "refused": 0}
        elif e["kind"] == "line" and n:
            for part in e["text"].split("\n"):
                m = RESULT.match(part)
                if m and "ms" not in values[n]:
                    values[n].update(cache=m[1], provider=m[2].strip(), ms=int(m[3].replace(",", "")))
                if "429" in part:
                    values[n]["refused"] += 1
                elif re.search(r"request \d+: 200", part):
                    values[n]["ok"] += 1
    return values


def subtitle_for(n, values):
    v, prev = values.get(n, {}), values.get(n - 1, {})
    sec = lambda ms: f"{ms / 1000:.1f}"
    texts = {
        1: lambda: f"A customer asks a support question. Tollgate passes it to an AI model "
                   f"({v['provider'].title()}). The answer takes {sec(v['ms'])} seconds.",
        2: lambda: f"The same question again. Tollgate remembers the answer: {v['ms']} milliseconds "
                   f"instead of {sec(prev['ms'])} seconds, and it costs nothing.",
        3: lambda: "The same question in different words. Tollgate recognises that it means the same "
                   "thing and reuses the remembered answer.",
        4: lambda: "Now a different order number. The question looks almost identical, but the old answer "
                   "would be wrong. Tollgate's safety check notices, and asks the AI again.",
        5: lambda: f"Each team has a limit: here, 5 questions a minute. The first {v['ok']} go through. "
                   f"The other {v['refused']} are turned away until the minute is up.",
        6: lambda: f"The main AI provider stops working. Tollgate switches to a backup "
                   f"({v['provider'].title()}) by itself, and the app never sees an error.",
        7: lambda: "Every question is counted, along with what it cost.",
    }
    try:
        return texts[n]()
    except (KeyError, ValueError):
        return ""


DASHBOARD_TEXT = ("A live dashboard shows how busy it is, how often answers come from memory, "
                  "how fast they are, and what they cost.")


# ---------------------------------------------------------------- timeline

def build_ops(events, start, values):
    """Map the run's events onto the video's timeline, from the first scene on."""
    ops, scenes = [], []
    shift, cut_from, n, scene_at = None, None, 0, start
    for e in events:
        t, kind = e["t"], e["kind"]
        if shift is None:
            if kind != "scene":
                continue  # the run's own title screen: the intro cards replace it
            shift = start - t
        if kind == "cut-start":
            cut_from = t
            continue
        if kind == "cut-end":
            shift -= (t - cut_from) - CUT_TO
            cut_from = None
            continue
        at = t + shift
        if kind == "scene":
            n += 1
            scene_at = at
            ops.append(Op(at, "clear"))
            scenes.append((at, n))
        elif kind == "pause":
            shift += reading_time(n, values, at - scene_at)
        elif kind == "line":
            for part in e["text"].replace("\r", "").split("\n"):
                if part.startswith("   Q: "):
                    duration = len(part) / TYPE_CPS
                    ops.append(Op(at, "type", part, e["color"], duration))
                    shift += duration
                    at += duration
                else:
                    ops.append(Op(at, "line", part, e["color"]))
    last = max(op.at + op.duration for op in ops)
    return ops, scenes, last + reading_time(n, values, last - scene_at)


def reading_time(n, values, already):
    words = len(subtitle_for(n, values).split())
    return max(2.5, words / READ_WPS + 1.5 - already)


# ---------------------------------------------------------------- drawing

def font(name, size):
    return ImageFont.truetype(FONT_DIR + name, size)


def wrap_words(text, fnt, width):
    rows, row = [], ""
    for word in text.split():
        candidate = f"{row} {word}".strip()
        if fnt.getlength(candidate) > width and row:
            rows.append(row)
            row = word
        else:
            row = candidate
    return rows + [row] if row else rows


def wrap_mono(text, color, width):
    if len(text) <= width:
        return [(text, color)]
    lead = text[: len(text) - len(text.lstrip())]
    rows, row = [], lead
    for word in text.lstrip().split(" "):
        candidate = f"{row} {word}" if row.strip() else row + word
        if len(candidate) > width and row.strip():
            rows.append(row)
            row = lead + "   " + word
        else:
            row = candidate
    return [(r, color) for r in rows + [row]]


def subtitle_band(img, text, fonts):
    if not text:
        return
    d = ImageDraw.Draw(img)
    d.rectangle([0, H - SUB_H, W, H], fill=(24, 24, 28))
    d.rectangle([0, H - SUB_H, W, H - SUB_H + 4], fill=CYAN)
    rows = wrap_words(text, fonts["sub"], W - 240)
    y = H - SUB_H // 2 - (len(rows) * 54) // 2 + 2
    for row in rows:
        d.text((W // 2, y + 27), row, font=fonts["sub"], fill=WHITE, anchor="mm")
        y += 54


def terminal_frame(ops, now, fonts, label, subtitle):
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
    while len(lines) > 1 and not lines[-1][0].strip() and not lines[-2][0].strip():
        lines.pop()
    width = int((W - 2 * MARGIN_X) / fonts["mono"].getlength("M"))
    lines = [row for text, color in lines for row in wrap_mono(text, color, width)]
    lines = lines[-((H - TOP - SUB_H - 30) // LINE_H):]

    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, W, 52], fill=BAR)
    d.text((24, 26), "Windows PowerShell  -  Tollgate demo", font=fonts["ui"], fill=(210, 210, 210), anchor="lm")
    d.text((W - 24, 26), label, font=fonts["ui_small"], fill=(140, 140, 140), anchor="rm")

    y = TOP
    for text, color in lines:
        rgb = COLORS.get(color, COLORS["Gray"])
        d.text((MARGIN_X, y), text, font=fonts["mono"], fill=rgb)
        # Outline the result of each step, so the eye goes straight to it.
        if RESULT.match(text) or "429 Too Many" in text:
            x0 = MARGIN_X + fonts["mono"].getlength(text[: len(text) - len(text.lstrip())])
            x1 = MARGIN_X + fonts["mono"].getlength(text)
            d.rounded_rectangle([x0 - 12, y - 4, x1 + 12, y + LINE_H - 8], radius=8, outline=rgb, width=3)
        y += LINE_H
    if int(now * 2) % 2 == 0 or typing:
        if typing and lines:
            x = MARGIN_X + fonts["mono"].getlength(lines[-1][0])
            cy = TOP + (len(lines) - 1) * LINE_H
        else:
            x, cy = MARGIN_X, TOP + len(lines) * LINE_H
        if cy < H - SUB_H - LINE_H:
            d.rectangle([x, cy + 6, x + 19, cy + LINE_H - 10], fill=(204, 204, 204))
    subtitle_band(img, subtitle, fonts)
    return img


def card_problem(fonts):
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.text((W // 2, 430), "Every time an app asks an AI a question,", font=fonts["head"], fill=WHITE, anchor="mm")
    d.text((W // 2, 520), "it pays for it, and it waits for it.", font=fonts["head"], fill=WHITE, anchor="mm")
    d.text((W // 2, 640), "Even when it asked the very same thing a minute ago.", font=fonts["sub"], fill=DIM,
           anchor="mm")
    return img


def box(d, xy, text, fonts, outline, fill=(24, 24, 28), fnt="sub"):
    d.rounded_rectangle(xy, radius=18, fill=fill, outline=outline, width=4)
    d.text(((xy[0] + xy[2]) // 2, (xy[1] + xy[3]) // 2), text, font=fonts[fnt], fill=WHITE, anchor="mm")


def arrow(d, x0, y0, x1, y1, color=DIM):
    d.line([x0, y0, x1, y1], fill=color, width=5)
    dx, dy = x1 - x0, y1 - y0
    length = (dx * dx + dy * dy) ** 0.5
    ux, uy = dx / length, dy / length
    d.polygon([(x1, y1), (x1 - 22 * ux + 11 * uy, y1 - 22 * uy - 11 * ux),
               (x1 - 22 * ux - 11 * uy, y1 - 22 * uy + 11 * ux)], fill=color)


def card_solution(fonts):
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.text((W // 2, 110), "Tollgate sits in the middle", font=fonts["head"], fill=CYAN, anchor="mm")
    box(d, (170, 300, 520, 420), "An app", fonts, DIM)
    box(d, (760, 270, 1160, 450), "Tollgate", fonts, CYAN, fill=(18, 40, 44), fnt="head")
    for i, name in enumerate(["Groq", "Gemini", "A local model"]):
        top = 210 + i * 110
        box(d, (1400, top, 1750, top + 80), name, fonts, DIM)
        arrow(d, 1160, 360, 1392, top + 40)
    arrow(d, 520, 360, 752, 360)
    d.text((1575, 560), "AI providers", font=fonts["ui"], fill=DIM, anchor="mm")
    points = [
        "Remembers answers, so a repeated question is instant and free",
        "Checks that a remembered answer really fits the new question",
        "Limits how much each team can use",
        "Switches to a backup when an AI provider fails",
    ]
    y = 650
    for p in points:
        d.ellipse([430, y + 14, 446, y + 30], fill=CYAN)
        d.text((475, y), p, font=fonts["sub"], fill=WHITE)
        y += 64
    d.text((W // 2, 1000), "What follows is a real run, recorded on my laptop.", font=fonts["ui"], fill=DIM,
           anchor="mm")
    return img


def dashboard_frame(shot, progress, fonts):
    zoom = 1.0 + 0.06 * progress  # slow push-in
    w, h = int(W / zoom), int(H / zoom)
    left, top = (W - w) // 2, int((H - h) * 0.2)
    img = shot.crop((left, top, left + w, top + h)).resize((W, H), Image.LANCZOS)
    subtitle_band(img, DASHBOARD_TEXT, fonts)
    return img


def card_end(fonts, author):
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    d.text((W // 2, 360), "Tollgate", font=fonts["title"], fill=CYAN, anchor="mm")
    d.text((W // 2, 470), "A smart gateway for AI apps, built in Java", font=fonts["head"], fill=WHITE, anchor="mm")
    if author:
        d.text((W // 2, 560), f"Built by {author}", font=fonts["sub"], fill=DIM, anchor="mm")
    d.text((W // 2, 690),
           "Java 25  ·  Spring Boot 4  ·  PostgreSQL + pgvector  ·  Redis  ·  Kafka  ·  Prometheus  ·  Grafana",
           font=fonts["ui"], fill=DIM, anchor="mm")
    d.text((W // 2, 790), "github.com/shresthbhargava/tollgate", font=fonts["head"], fill=CYAN, anchor="mm")
    return img


def faded(img, now, start, end, fade=0.4):
    """Fade in from black at the start and out to black at the end."""
    alpha = min(1.0, (now - start) / fade, (end - now) / fade)
    return img if alpha >= 1.0 else Image.blend(Image.new("RGB", (W, H), BG), img, max(0.0, alpha))


# ---------------------------------------------------------------- main

def main():
    p = argparse.ArgumentParser()
    p.add_argument("run")
    p.add_argument("out")
    p.add_argument("--dashboard")
    p.add_argument("--author", default="Shresth Bhargava")
    p.add_argument("--label", default="Real run, not a mock-up")
    a = p.parse_args()

    fonts = {
        "mono": font("CascadiaMono.ttf", 32), "ui": font("segoeui.ttf", 26), "ui_small": font("segoeui.ttf", 20),
        "sub": font("segoeui.ttf", 40), "head": font("segoeuib.ttf", 58), "title": font("segoeuib.ttf", 130),
    }
    with open(a.run, encoding="utf-8") as f:
        events = [json.loads(line) for line in f if line.strip()]
    values = scene_values(events)

    # Timeline: problem card, solution card, the run, the dashboard, the end card.
    problem_end, solution_end = 5.0, 15.0
    ops, scenes, run_end = build_ops(events, solution_end + 0.3, values)
    shot = Image.open(a.dashboard).convert("RGB").resize((W, H)) if a.dashboard else None
    dash_end = run_end + (9.0 if shot else 0.0)
    total = dash_end + 6.0

    cards = {"problem": card_problem(fonts), "solution": card_solution(fonts), "end": card_end(fonts, a.author)}
    writer = imageio_ffmpeg.write_frames(a.out, (W, H), fps=FPS, codec="libx264", pix_fmt_out="yuv420p",
                                         macro_block_size=1,
                                         output_params=["-crf", "20", "-preset", "medium", "-movflags", "+faststart"])
    writer.send(None)
    previous_key, previous = None, Image.new("RGB", (W, H), BG)
    for i in range(int(total * FPS)):
        now = i / FPS
        if now < problem_end:
            frame = faded(cards["problem"], now, 0.0, problem_end)
        elif now < solution_end:
            frame = faded(cards["solution"], now, problem_end, solution_end)
        elif now < run_end:
            n = max((s for at, s in scenes if at <= now), default=0)
            key = (sum(1 for op in ops if op.at <= now), int(now * 2) % 2, n,
                   any(op.kind == "type" and op.at <= now < op.at + op.duration for op in ops) and round(now, 2))
            if key != previous_key:
                previous = terminal_frame(ops, now, fonts, a.label, subtitle_for(n, values))
                previous_key = key
            frame = previous
        elif now < dash_end:
            progress = (now - run_end) / (dash_end - run_end)
            frame = dashboard_frame(shot, progress, fonts)
            if progress < 0.05:
                frame = Image.blend(previous, frame, progress / 0.05)
        else:
            frame = faded(cards["end"], now, dash_end, total + 1.0, fade=0.6)
        writer.send(frame.tobytes())
    writer.close()
    print(f"{a.out}: {total:.1f} s, {int(total * FPS)} frames")


if __name__ == "__main__":
    main()
