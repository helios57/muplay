#!/usr/bin/env python3
"""Writes a small made-up music and audiobook library for the store screenshots.

    python3 ci/showcase-library.py <empty directory>

Every artist, title and cover is invented and drawn here, so a published screenshot shows nobody's
private library and nobody else's artwork. The sound is a quiet synthesised chord. Serve
<directory>/Music and <directory>/Audiobooks from a throwaway Navidrome (never the shared CI one)
and hand its address to `ci/store-screenshots.sh --server`.
"""

import math
import os
import random
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

from PIL import Image, ImageDraw

MUSIC = [
    ("Neon Harbour", "Midnight Ferry", 2024, ["Cast Off", "Harbour Lights", "Slow Water", "Last Boat Home"]),
    ("The Tin Kite Club", "Tall Grass", 2021, ["Open Window", "Tall Grass", "Sunday Bicycle", "Swallows"]),
    ("Juniper & Vale", "Letters from the Ridge", 2023, ["First Snow", "Letters", "Woodsmoke", "The Long Way Down"]),
    ("Orbit Kids", "Rocket Weather", 2025, ["Countdown", "Rocket Weather", "Zero G", "Splashdown"]),
    ("Saltmarsh Quartet", "Low Tide Studies", 2019, ["Study in Grey", "Heron", "Reeds", "Turning Tide"]),
    ("Velvet Circuit", "Afterglow", 2022, ["Switch On", "Afterglow", "Static Hearts", "Power Down"]),
    ("Mira Solberg", "Northbound", 2020, ["Northbound", "Pine", "Ferry Town", "Aurora"]),
    ("Copper Street Band", "Brass & Rain", 2018, ["Umbrella Parade", "Brass & Rain", "Puddles", "Encore"]),
]
BOOKS = [
    ("Elin Marsh", "The Lighthouse at Farrow Point", 2022, 6),
    ("Tomas Reed", "A Map of Quiet Places", 2020, 5),
    ("Ida Falk", "The Clockmaker's Fox", 2023, 7),
    ("Jonas Brandt", "Eleven Days Upriver", 2019, 5),
    ("Nora Winther", "Under the Glass Mountain", 2024, 6),
]
PALETTES = [
    ("#1b1f5e", "#ff6b6b", "#ffd166"), ("#20462f", "#a7d676", "#f7f3d0"), ("#3a2747", "#e9a6c1", "#fbe4d5"),
    ("#0d1b3e", "#4cc9f0", "#f72585"), ("#274156", "#9fc6d3", "#f2efe6"), ("#2b0f3f", "#b5179e", "#ffb703"),
    ("#0b3142", "#5fd3bc", "#e6f8f1"), ("#5a2a12", "#e07a3f", "#f9e2b7"), ("#123b4a", "#f4a259", "#fff3dc"),
    ("#2f3e2e", "#c9b458", "#f3efda"), ("#4a1d2f", "#f08a5d", "#f9ed69"), ("#16324f", "#7fb7be", "#f3d9b1"),
    ("#2d2a55", "#8fa6e8", "#eef1ff"),
]
SIZE = 600


def cover(path, index):
    """One of four simple motifs, in the palette for this index."""
    dark, mid, light = PALETTES[index % len(PALETTES)]
    rng = random.Random(index)
    image = Image.new("RGB", (SIZE * 2, SIZE * 2), dark)
    draw = ImageDraw.Draw(image)
    side = SIZE * 2
    motif = index % 4
    if motif == 0:  # a low sun over waves
        draw.ellipse((side * 0.28, side * 0.16, side * 0.72, side * 0.60), fill=light)
        for row in range(6):
            base = side * (0.52 + row * 0.09)
            top = [(x, base + 26 * math.sin(x / 95 + row * 1.3)) for x in range(0, side + 20, 20)]
            draw.polygon(top + [(side, side), (0, side)], fill=mid if row % 2 == 0 else dark)
    elif motif == 1:  # hills
        draw.rectangle((0, 0, side, side), fill=light)
        draw.ellipse((side * 0.62, side * 0.12, side * 0.82, side * 0.32), fill=mid)
        for row, colour in enumerate((mid, dark)):
            base = side * (0.52 + row * 0.2)
            top = [(x, base + 90 * math.sin(x / (210 + 60 * row) + row * 2)) for x in range(0, side + 20, 20)]
            draw.polygon(top + [(side, side), (0, side)], fill=colour)
    elif motif == 2:  # rings
        for step in range(9, 0, -1):
            radius = side * 0.055 * step
            draw.ellipse((side * 0.5 - radius, side * 0.5 - radius, side * 0.5 + radius, side * 0.5 + radius),
                         fill=(mid, light, dark)[step % 3])
    else:  # a night sky with bars
        for _ in range(70):
            x, y, r = rng.random() * side, rng.random() * side * 0.6, rng.choice((3, 4, 7))
            draw.ellipse((x - r, y - r, x + r, y + r), fill=light)
        for bar in range(12):
            height = side * (0.12 + 0.36 * rng.random())
            left = side * bar / 12 + 10
            draw.rectangle((left, side - height, left + side / 12 - 20, side), fill=mid if bar % 3 else light)
    image.resize((SIZE, SIZE), Image.LANCZOS).save(path, quality=92)


def track(path, art, seconds, root, tags):
    chord = "+".join(f"0.06*sin(2*PI*{root * ratio:.2f}*t)" for ratio in (1, 1.25, 1.5))
    command = ["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"aevalsrc={chord}:s=16000:d={seconds}",
               "-i", art, "-map", "0:a", "-map", "1:v", "-c:a", "libmp3lame", "-b:a", "32k", "-c:v", "copy",
               "-disposition:v", "attached_pic", "-id3v2_version", "3"]
    for key, value in tags.items():
        command += ["-metadata", f"{key}={value}"]
    subprocess.run(command + [path], check=True)


def main():
    if len(sys.argv) != 2 or (os.path.isdir(sys.argv[1]) and os.listdir(sys.argv[1])):
        raise SystemExit("usage: showcase-library.py <empty directory>")
    root = sys.argv[1]
    index = 0
    pool = ThreadPoolExecutor(max_workers=6)
    jobs = []
    for artist, album, year, titles in MUSIC:
        folder = os.path.join(root, "Music", artist, album)
        os.makedirs(folder)
        art = os.path.join(folder, "cover.jpg")
        cover(art, index)
        for number, title in enumerate(titles, 1):
            jobs.append(pool.submit(track, os.path.join(folder, f"{number:02d} {title}.mp3"), art, 170 + (index * 37 + number * 23) % 95,
                  196 + 14 * ((index + number) % 8),
                  {"title": title, "artist": artist, "album_artist": artist, "album": album, "track": number, "date": year}))
        index += 1
    for author, book, year, chapters in BOOKS:
        folder = os.path.join(root, "Audiobooks", author, book)
        os.makedirs(folder)
        art = os.path.join(folder, "cover.jpg")
        cover(art, index)
        for number in range(1, chapters + 1):
            jobs.append(pool.submit(track, os.path.join(folder, f"{number:02d}.mp3"), art, 600 + 41 * number, 147,
                  {"title": f"Chapter {number}", "artist": author, "album_artist": author, "album": book,
                   "track": number, "date": year, "genre": "Audiobook"}))
        index += 1
    for job in jobs:
        job.result()
    print(f"{len(MUSIC)} albums and {len(BOOKS)} books in {root}")


if __name__ == "__main__":
    main()
