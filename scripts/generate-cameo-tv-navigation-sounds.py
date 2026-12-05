"""Regenerate Cameo's original 48 kHz, 16-bit PCM TV navigation cues."""

import argparse
import math
from pathlib import Path
import random
import struct
import wave


SAMPLE_RATE = 48_000


def render(path, length_ms, partials, noise_ms, peak):
    count = int(SAMPLE_RATE * length_ms / 1000)
    noise = random.Random(7)
    samples = []
    filtered_noise = 0.0
    for index in range(count):
        seconds = index / SAMPLE_RATE
        value = sum(
            level * math.sin(2 * math.pi * frequency * seconds) * math.exp(-seconds / (decay_ms / 1000))
            for frequency, level, decay_ms in partials
        )
        if seconds < noise_ms / 1000:
            filtered_noise += 0.25 * (noise.uniform(-1, 1) - filtered_noise)
            value += 0.18 * filtered_noise * (1 - seconds / (noise_ms / 1000))
        attack = min(1.0, seconds / 0.0006)
        release = min(1.0, (count - index) / (SAMPLE_RATE * 0.004))
        samples.append(value * attack * release)

    scale = peak / max(abs(sample) for sample in samples)
    pcm = [int(max(-1, min(1, sample * scale)) * 32767) for sample in samples]
    with wave.open(str(path), "wb") as output:
        output.setnchannels(1)
        output.setsampwidth(2)
        output.setframerate(SAMPLE_RATE)
        output.writeframes(struct.pack(f"<{len(pcm)}h", *pcm))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    destination = parser.parse_args().directory
    render(destination / "cameo_tv_move.wav", 26, [(2150, 0.55, 3.2), (1150, 0.40, 5.5), (420, 0.18, 7.0)], 2.0, 10 ** (-15 / 20))
    render(destination / "cameo_tv_select.wav", 48, [(880, 0.55, 9.0), (1320, 0.32, 6.0), (300, 0.30, 12.0)], 3.0, 10 ** (-13 / 20))
