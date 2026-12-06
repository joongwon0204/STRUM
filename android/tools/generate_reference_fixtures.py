#!/usr/bin/env python3
"""Run the pinned public Android RangeFinder on a host to regenerate numeric test data."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request

REVISION = "8a561299c8e41f80b7ea532a553d90cc87d1a04c"
BASE = f"https://raw.githubusercontent.com/MangoForest/LLAP/{REVISION}/app/src/main/cpp/"
SOURCES = ("RangeFinder.cpp", "RangeFinder.h", "DSPSplitComplex.h")
PROBE = r'''
#include <cstdio>
#include <cmath>
#include <cstring>
#define private public
#include "RangeFinder.h"
#undef private

int main(int argc, char** argv) {
    if (argc != 4) return 1;
    FILE* impulse = std::fopen(argv[1], "w");
    FILE* input = std::fopen(argv[2], "wb");
    FILE* output = std::fopen(argv[3], "w");
    if (!impulse || !input || !output) return 2;
    std::fprintf(impulse, "decimated_index,raw_i\n");
    RangeFinder pulse(1920, 8, 17500.0f, 350.0f);
    for (int block = 0; block < 4; ++block) {
        int16_t* data = pulse.GetRecDataBuffer(512);
        std::memset(data, 0, 512 * sizeof(int16_t));
        if (block == 0) data[0] = 16384;
        pulse.GetBaseBand();
        for (int k = 0; k < 32; ++k)
            std::fprintf(impulse, "%d,%.9g\n", block * 32 + k, pulse.mBaseBandReal[0][k]);
    }
    std::fprintf(output, "block,tone,raw_i,raw_q\n");
    RangeFinder receiver(1920, 8, 17500.0f, 350.0f);
    const double pi = std::acos(-1.0);
    for (int block = 0; block < 16; ++block) {
        int16_t* data = receiver.GetRecDataBuffer(512);
        for (int n = 0; n < 512; ++n) {
            double t = (block * 512 + n) / 48000.0;
            double path = 0.2 + 0.01 * std::sin(2 * pi * 6 * t);
            double sample = 0;
            for (int f = 0; f < 8; ++f) {
                double hz = 17500.0 + f * 350;
                sample += 0.02 / 8 * std::cos(2 * pi * hz * t - 2 * pi * hz * path / 343.42);
            }
            data[n] = static_cast<int16_t>(std::lround(sample * 32767));
            unsigned value = static_cast<uint16_t>(data[n]);
            std::fputc(value & 255, input);
            std::fputc((value >> 8) & 255, input);
        }
        receiver.GetBaseBand();
        for (int f = 0; f < 8; ++f)
            std::fprintf(output, "%d,%d,%.9g,%.9g\n", block, f,
                         receiver.mBaseBandReal[f][31], receiver.mBaseBandImage[f][31]);
    }
    std::fclose(impulse); std::fclose(input); std::fclose(output);
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference-dir", type=Path, help="Use an already downloaded pinned source tree")
    args = parser.parse_args()
    compiler = shutil.which("clang++") or shutil.which("c++")
    if not compiler:
        parser.error("A C++17 host compiler is required")
    output = Path(__file__).resolve().parents[1] / "app/src/test/resources"
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="strum-llap-reference-") as tmp:
        build = Path(tmp)
        for name in SOURCES:
            if args.reference_dir:
                contents = (args.reference_dir / name).read_bytes()
            else:
                with urllib.request.urlopen(BASE + name, timeout=30) as response:
                    contents = response.read()
            (build / name).write_bytes(contents)
            print(name, hashlib.sha256(contents).hexdigest())
        # RangeFinder does not use controller I/O in GetBaseBand; leave its include inert.
        (build / "AudioController.h").write_text("// Host-only stub for unused Android controller include.\n")
        (build / "probe.cpp").write_text(PROBE)
        subprocess.run([compiler, "-std=c++17", "-O2", "RangeFinder.cpp", "probe.cpp", "-o", "probe"], cwd=build, check=True)
        subprocess.run([str(build / "probe"), str(output / "legacy_cic_impulse.csv"),
                        str(output / "legacy_input.pcm16le"), str(output / "legacy_baseband.csv")], check=True)
    print("Generated fixtures from MangoForest/LLAP revision", REVISION)


if __name__ == "__main__":
    main()
