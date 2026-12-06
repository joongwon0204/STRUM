#!/usr/bin/env python3
"""Inspect an exported STRUM session with Python's standard library only."""
import argparse
import csv
import json
import statistics
import sys
import wave
from pathlib import Path


def inspect(directory: Path) -> int:
    metadata = json.loads((directory / "metadata.json").read_text())
    with wave.open(str(directory / "audio.wav"), "rb") as wav:
        channels, rate, total, width = wav.getnchannels(), wav.getframerate(), wav.getnframes(), wav.getsampwidth()
    errors = []
    if (channels, rate, width) != (metadata["channels"], metadata["sample_rate"], 2):
        errors.append("WAV format does not match metadata")
    cursor, count, positions = 0, 0, 0
    processing = []
    hardware_stamps = 0
    duplicated_blocks = 0
    full_blocks = 0
    absolute_blocks = 0
    one_d_valid = 0
    one_d_discontinuous = 0
    one_d_last = None
    with (directory / "frames.csv").open(newline="") as source:
        for row in csv.DictReader(source):
            first, size = int(row["first_frame"]), int(row["frame_count"])
            if first != cursor:
                errors.append(f"CSV frame discontinuity: expected {cursor}, got {first}")
            cursor = first + size
            count += 1
            positions += bool(row["x_m"] and row["y_m"])
            hardware_stamps += bool(row["audio_timestamp_boottime_ns"])
            if metadata.get("tracking_mode") == "relative_1d":
                if row.get("one_d_channel") != str(metadata.get("one_d_channel")):
                    errors.append("1D row channel does not match selected channel")
                one_d_valid += row.get("one_d_valid") == "true"
                one_d_discontinuous += row.get("one_d_continuous") == "false"
                if row.get("one_d_displacement_m"):
                    one_d_last = float(row["one_d_displacement_m"])

            if size == metadata["block_frames"]:
                full_blocks += 1
                duplicated_blocks += row.get("duplicated_input", "").lower() == "true" or float(row.get("identical_fraction", "0")) > 0.999
                absolute_blocks += row.get("absolute_calibrated", "").lower() == "true"
                processing.append(float(row["dsp_ms"]))
    if cursor != total:
        errors.append(f"CSV ends at frame {cursor}, WAV has {total}")
    if metadata.get("recorded_frames") != total:
        errors.append("Final metadata recorded_frames does not match WAV")
    with (directory / "events.csv").open(newline="") as source:
        events = list(csv.DictReader(source))
    print(f"Device: {metadata['device']}")
    print(f"Audio: {channels} ch, {rate} Hz, {total / rate:.2f} s ({total} frames)")
    print(f"Complete software session: {metadata.get('complete')}; error: {metadata.get('error')}")
    print(f"Blocks: {count}; with 2D estimates: {positions}; with hardware timestamps: {hardware_stamps}")
    calibration_file = directory / "calibration.csv"
    if calibration_file.exists():
        with calibration_file.open(newline="") as source:
            calibration = list(csv.DictReader(source))
        if calibration:
            print(f"Final baseline calibration state: {calibration[-1]['state']}")
            if calibration[-1]["state"] == "REJECTED":
                print("Baseline was rejected; raw capture is available but this session does not establish valid 2D tracking.")
    if processing:
        ordered = sorted(processing)
        p95 = ordered[min(len(ordered) - 1, int((len(ordered) - 1) * 0.95))]
        budget = metadata["block_frames"] / rate * 1000
        print(f"DSP: mean {statistics.mean(processing):.3f} ms, p95 {p95:.3f} ms, max {max(processing):.3f} ms; block duration {budget:.3f} ms")
    if channels == 2:
        print(f"Bit-identical stereo blocks: {duplicated_blocks}/{full_blocks}")
        if full_blocks and duplicated_blocks / full_blocks > 0.99:
            print("Both recorded channels are copies; this input route cannot support two-microphone 2D tracking.")
    if metadata.get("schema_version", 1) >= 3:
        print(f"Baseline mode: {metadata.get('baseline_mode')}; absolute-calibrated blocks: {absolute_blocks}")
    if metadata.get("tracking_mode") == "relative_1d":
        print(f"1D channel: {metadata.get('one_d_channel')}; valid blocks: {one_d_valid}; continuity-warning blocks: {one_d_discontinuous}; final observed displacement: {one_d_last} m")
        print(f"Manual 1D zero events: {sum(row['label'] == 'one_d_zero' for row in events)}")
        print("1D values are relative phase path/2 estimates, not calibrated absolute hand range.")
    print(f"Label starts: {sum(row['label'] == 'label_begin' for row in events)}")
    print("Positions are estimates; manual labels and estimates are not position ground truth.")
    for error in errors:
        print(f"ERROR: {error}", file=sys.stderr)
    if errors or not metadata.get("complete"):
        return 2
    print("WAV / CSV / metadata frame counts agree. Hardware continuity still needs timestamp analysis.")
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("session", type=Path)
    args = parser.parse_args()
    try:
        raise SystemExit(inspect(args.session))
    except (OSError, ValueError, KeyError, wave.Error) as exc:
        parser.exit(2, f"Cannot inspect session: {exc}\n")
