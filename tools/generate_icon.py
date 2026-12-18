"""Generate the shared Nemesis Internet launcher/package icon."""
import math
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SIZE = 192


def distance_to_segment(x, y, ax, ay, bx, by):
    t = max(0, min(1, ((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / ((bx - ax)**2 + (by - ay)**2)))
    return math.hypot(x - ax - t * (bx - ax), y - ay - t * (by - ay))


def rounded_box(x, y, x1, y1, x2, y2, radius):
    return math.hypot(max(x1 + radius - x, 0, x - x2 + radius),
                      max(y1 + radius - y, 0, y - y2 + radius)) <= radius


def sample(x, y):
    if not rounded_box(x, y, 5, 5, 187, 187, 26):
        return (0, 0, 0, 0)
    if not rounded_box(x, y, 8, 8, 184, 184, 24):
        return (8, 12, 14, 255)
    shade = int(23 - 11 * (y / SIZE))
    fill = (shade + 12, shade + 21, shade + 25, 255)
    cyan = (10, 189, 219, 255)
    # Display at left and phone at right connected by a bidirectional arrow.
    for box in [(26, 57, 83, 112, 7), (121, 44, 161, 128, 8)]:
        if rounded_box(x, y, *box) and not rounded_box(x, y, box[0]+5, box[1]+5, box[2]-5, box[3]-5, 3):
            return cyan
    strokes = [(39, 125, 70, 125), (54, 112, 54, 125), (91, 80, 113, 80),
               (107, 74, 113, 80), (107, 86, 113, 80), (91, 99, 113, 99),
               (91, 99, 97, 93), (91, 99, 97, 105), (134, 115, 148, 115)]
    if any(distance_to_segment(x, y, *segment) <= 2.6 for segment in strokes):
        return cyan
    return fill


def chunk(name, data):
    return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data) & 0xffffffff)


def main():
    raw = bytearray()
    for y in range(SIZE):
        raw.append(0)
        for x in range(SIZE):
            values = [sample(x + dx, y + dy) for dx in (.25, .75) for dy in (.25, .75)]
            raw.extend(sum(ch) // 4 for ch in zip(*values))
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    icon = ROOT / "common/res/drawable-nodpi/ic_link.png"
    icon.parent.mkdir(parents=True, exist_ok=True)
    icon.write_bytes(data)
    (ROOT / "package/icon.png").write_bytes(data)


if __name__ == "__main__":
    main()
