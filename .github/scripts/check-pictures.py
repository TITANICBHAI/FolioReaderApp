"""Opens the pictures PictureFormatsTest wrote and compares them with the same patterns drawn here."""
import sys
from PIL import Image


def flat(x, y):
    colours = [(0, 0, 0), (255, 255, 255), (204, 34, 0), (0, 102, 221), (34, 170, 68)]
    return colours[(x // 5 + y // 3) % 5] + (255,)


def smooth(x, y):
    return (x % 256, y % 256, (x + y) // 3 % 256, 255)


def noise(x, y):
    return ((x * 7919 + y * 104729) % 251, (x * 31 + y * 17) % 256, (x ^ y) & 255, 255)


def holed(x, y):
    return (0, 0, 0, 0) if x < 12 else flat(x, y)


def dot(x, y):
    return (9, 8, 7, 255)


# file, pattern, size, how far a channel may be off on average (0 = every pixel exact)
CASES = [
    ('flat.bmp', flat, (37, 23), 0),
    ('smooth.bmp', smooth, (300, 280), 0),
    ('flat.tif', flat, (37, 23), 0),
    ('smooth.tif', smooth, (300, 280), 0),
    ('holed.tif', holed, (37, 23), 0),
    ('flat.gif', flat, (37, 23), 0),
    # Pillow's own dithered 256-colour version of this gradient is about 9 away.
    ('smooth.gif', smooth, (300, 280), 10),
    ('noise.gif', noise, (211, 197), 40),
    ('holed.gif', holed, (37, 23), 0),
    ('dot.gif', dot, (1, 1), 0),
]

failed = False
for name, pattern, size, slack in CASES:
    with Image.open(f'{sys.argv[1]}/{name}') as picture:
        picture.load()
        got = picture.convert('RGBA')
    assert got.size == size, f'{name}: {got.size} instead of {size}'
    total = worst = 0
    for y in range(size[1]):
        for x in range(size[0]):
            want = pattern(x, y)
            have = got.getpixel((x, y))
            if want[3] == 0:
                # What colour a see-through pixel has makes no difference.
                difference = 0 if have[3] == 0 else 255
            else:
                difference = max(abs(a - b) for a, b in zip(want, have))
            total += difference
            worst = max(worst, difference)
    mean = total / (size[0] * size[1])
    good = worst == 0 if slack == 0 else mean <= slack
    print(f"{'ok ' if good else 'BAD'} {name}: mean difference {mean:.2f}, worst {worst}")
    failed |= not good
sys.exit(1 if failed else 0)
