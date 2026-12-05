"""Regenerate Cameo's original launch sound as a 48 kHz, 16-bit PCM WAV."""

import argparse
import math
from pathlib import Path
import struct
import wave


SAMPLE_RATE = 48_000
DURATION = 0.94
PEAK = 0.13


def pulse(elapsed, start, frequency, level):
    time = elapsed - start
    if time < 0:
        return 0.0
    envelope = (1.0 - math.exp(-time / 0.018)) * math.exp(-time / 0.15)
    fundamental = math.sin(math.tau * frequency * time)
    overtone = 0.16 * math.sin(math.tau * 2.01 * frequency * time)
    return level * envelope * (fundamental + overtone)


def write_sound(destination):
    samples = []
    for index in range(round(DURATION * SAMPLE_RATE)):
        elapsed = index / SAMPLE_RATE
        fade = max(0.0, min(1.0, (DURATION - elapsed) / 0.10))
        blended = pulse(elapsed, 0.0, 293.66, 0.75) + pulse(elapsed, 0.105, 370.0, 0.42)
        samples.append(fade * blended)

    gain = PEAK * 32767 / max(abs(sample) for sample in samples)
    frames = struct.pack(f"<{len(samples)}h", *(round(sample * gain) for sample in samples))
    with wave.open(str(destination), "wb") as output:
        output.setnchannels(1)
        output.setsampwidth(2)
        output.setframerate(SAMPLE_RATE)
        output.writeframes(frames)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    write_sound(parser.parse_args().destination)
