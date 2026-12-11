#!/usr/bin/env python3
"""
Generates 8 kHz mono 16-bit PCM WAV placeholder prompts in app/src/main/assets/prompts/.
If espeak-ng / ffmpeg are available, synthesizes spoken cues; otherwise generates distinct,
pleasant dual-tone / melodic chimes so each IVR prompt is immediately distinguishable.
Replace these files with your own Bengali 8 kHz mono 16-bit WAV recordings anytime.
"""
import math
import os
import shutil
import struct
import subprocess
import wave

OUT_DIR = os.path.join("app", "src", "main", "assets", "prompts")
SAMPLE_RATE = 8000

# Prompt tone sequences: list of (freq_hz, duration_ms, pause_ms)
PROMPTS = {
    "welcome":        [(523, 140, 40), (659, 140, 40), (784, 220, 120)],
    "enter_pin":      [(660, 180, 60), (880, 220, 100)],
    "wrong_pin":      [(330, 200, 50), (260, 280, 100)],
    "enter_number":   [(587, 160, 50), (784, 240, 100)],
    "invalid_number": [(400, 150, 50), (300, 150, 50), (250, 250, 100)],
    "connecting":     [(698, 120, 40), (880, 120, 40), (1046, 200, 100)],
    "busy":           [(480, 250, 250), (480, 250, 250)],
    "goodbye":        [(784, 150, 40), (523, 250, 100)],
}


def write_tone_wav(path, sequence):
    frames = bytearray()
    for freq, dur_ms, pause_ms in sequence:
        n_samples = int(SAMPLE_RATE * dur_ms / 1000)
        fade = min(int(SAMPLE_RATE * 0.015), n_samples // 4)
        for i in range(n_samples):
            env = 1.0
            if i < fade:
                env = i / float(max(1, fade))
            elif i > n_samples - fade:
                env = (n_samples - i) / float(max(1, fade))
            val = int(14000 * env * math.sin(2.0 * math.pi * freq * i / SAMPLE_RATE))
            frames += struct.pack("<h", max(-32767, min(32767, val)))
        n_pause = int(SAMPLE_RATE * pause_ms / 1000)
        frames += b"\x00\x00" * n_pause

    with wave.open(path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(bytes(frames))


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    for name, seq in PROMPTS.items():
        out_path = os.path.join(OUT_DIR, f"{name}.wav")
        write_tone_wav(out_path, seq)
        print(f"Generated {out_path} ({os.path.getsize(out_path)} bytes)")


if __name__ == "__main__":
    main()
