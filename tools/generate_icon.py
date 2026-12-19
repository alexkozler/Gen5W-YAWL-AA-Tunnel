"""Render the YAWL AA Tunnel sailboat icon at 192 px for both apps and the package."""
import math
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SIZE = 192
BACKGROUND = (39, 70, 111, 255)
SAIL = (255, 243, 220, 255)
ACCENT = (109, 224, 198, 255)
SVG = '''<svg xmlns="http://www.w3.org/2000/svg" width="192" height="192" viewBox="0 0 100 100" stroke-linejoin="round">
  <title>YAWL AA Tunnel: the small sail is a two-way link</title>
  <rect x="2" y="2" width="96" height="96" rx="21" fill="#27466F"/>
  <path d="M56 9 C64 30 76 46 92 56 C81 58.5 69 59 56 58.5 Z" fill="#FFF3DC" stroke="#FFF3DC" stroke-width="2"/>
  <path d="M12 27 H44 M34 17 L44 27 L34 37 M46 49 H14 M24 39 L14 49 L24 59" fill="none" stroke="#6DE0C6" stroke-width="6" stroke-linecap="round"/>
  <path d="M8 66 C34 70.5 65 69.5 93 62 C89 78 78 87 64 87 H36 C22 87 12 79 8 66 Z" fill="#6DE0C6" stroke="#6DE0C6" stroke-width="2"/>
</svg>
'''


def cubic(start, control1, control2, end, steps=24):
    points = []
    for i in range(1, steps + 1):
        t = i / steps
        u = 1 - t
        points.append(tuple(u**3 * start[a] + 3 * u*u*t * control1[a] + 3 * u*t*t * control2[a] + t**3 * end[a]
                            for a in range(2)))
    return points


SAIL_POINTS = ([(56, 9)] + cubic((56, 9), (64, 30), (76, 46), (92, 56))
               + cubic((92, 56), (81, 58.5), (69, 59), (56, 58.5)))
HULL_POINTS = ([(8, 66)] + cubic((8, 66), (34, 70.5), (65, 69.5), (93, 62))
               + cubic((93, 62), (89, 78), (78, 87), (64, 87)) + [(36, 87)]
               + cubic((36, 87), (22, 87), (12, 79), (8, 66)))
ARROWS = [(12, 27, 44, 27), (34, 17, 44, 27), (44, 27, 34, 37),
          (46, 49, 14, 49), (24, 39, 14, 49), (14, 49, 24, 59)]


def distance_to_segment(x, y, ax, ay, bx, by):
    length2 = (bx - ax)**2 + (by - ay)**2
    if length2 == 0:
        return math.hypot(x - ax, y - ay)
    t = max(0, min(1, ((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / length2))
    return math.hypot(x - ax - t * (bx - ax), y - ay - t * (by - ay))


def rounded_box(x, y, x1, y1, x2, y2, radius):
    return math.hypot(max(x1 + radius - x, 0, x - x2 + radius),
                      max(y1 + radius - y, 0, y - y2 + radius)) <= radius


def filled_path(x, y, points, bounds):
    left, top, right, bottom = bounds
    if not (left - 1 <= x <= right + 1 and top - 1 <= y <= bottom + 1):
        return False
    inside = False
    ax, ay = points[-1]
    for bx, by in points:
        if (ay > y) != (by > y) and x < (bx - ax) * (y - ay) / (by - ay) + ax:
            inside = not inside
        if distance_to_segment(x, y, ax, ay, bx, by) <= 1:
            return True
        ax, ay = bx, by
    return inside


def sample(x, y):
    x *= 100 / SIZE
    y *= 100 / SIZE
    if not rounded_box(x, y, 2, 2, 98, 98, 21):
        return (0, 0, 0, 0)
    if filled_path(x, y, SAIL_POINTS, (56, 9, 92, 59)):
        return SAIL
    if filled_path(x, y, HULL_POINTS, (8, 62, 93, 87)):
        return ACCENT
    if 8 <= x <= 50 and 13 <= y <= 63 and any(distance_to_segment(x, y, *line) <= 3 for line in ARROWS):
        return ACCENT
    return BACKGROUND


def chunk(name, data):
    return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data) & 0xffffffff)


def main():
    raw = bytearray()
    for y in range(SIZE):
        raw.append(0)
        for x in range(SIZE):
            values = [sample(x + dx, y + dy) for dx in (.25, .75) for dy in (.25, .75)]
            alpha = sum(value[3] for value in values)
            # PNG stores straight alpha; do not darken the colored outer edge.
            rgb = [sum(value[c] * value[3] for value in values) // alpha if alpha else 0 for c in range(3)]
            raw.extend(rgb + [alpha // len(values)])
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    (ROOT / "icon.svg").write_bytes(SVG.encode("utf-8"))
    icon = ROOT / "common/res/drawable-nodpi/ic_link.png"
    icon.parent.mkdir(parents=True, exist_ok=True)
    icon.write_bytes(data)
    (ROOT / "package/icon.png").write_bytes(data)


if __name__ == "__main__":
    main()
