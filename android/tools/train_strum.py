#!/usr/bin/env python3
"""Fit the on-device strum thresholds from exported 1D collection sessions."""

import argparse
import csv
import io
import itertools
import json
import math
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from zipfile import ZipFile

PROTOCOL = "strum_handheld_downstroke_v3"
SAMPLE_RATE = 48_000
BLOCK_FRAMES = 512
WINDOW_BLOCKS = 10
MIN_VALID_BLOCKS = 8
RELEASE_BLOCKS = 4
REFRACTORY_BLOCKS = 17
PROFILE_FIELDS = (
    "device", "sample_rate", "block_frames", "channels", "audio_source",
    "requested_input_layout", "output_logical_channel", "one_d_channel",
    "frequencies_hz", "digital_amplitude", "temperature_c", "media_volume", "spatialization_excluded",
    "one_d_frontend",
)
POSITIVE = {"strum_down"}
NEGATIVE = {"return_up", "idle", "slow", "side", "grip", "touch"}
RECORD_FILES = {"metadata.json", "events.csv", "frames.csv"}


@dataclass
class Trial:
    label: str
    windows: list


@dataclass
class Session:
    name: str
    started: str
    profile: dict
    trials: list


def files_from(path):
    """Read the three small training inputs from exports without extracting PCM."""
    if path.is_dir():
        folders = sorted({file.parent for file in path.rglob("metadata.json")})
        for folder in folders:
            yield folder.name, {
                name: (folder / name).read_text(encoding="utf-8")
                for name in RECORD_FILES if (folder / name).is_file()
            }
    else:
        with ZipFile(path) as archive:
            folders = {}
            for member in archive.namelist():
                prefix, _, name = member.rpartition("/")
                if name in RECORD_FILES:
                    folders.setdefault(prefix, {})[name] = member
            for prefix, members in sorted(folders.items()):
                yield prefix or path.stem, {
                    name: archive.read(member).decode("utf-8") for name, member in members.items()
                }


def read_session(name, files):
    metadata = json.loads(files["metadata.json"])
    if (metadata.get("complete") is not True or metadata.get("collection_protocol") != PROTOCOL
            or metadata.get("capture_mode") != "COLLECT"
            or metadata.get("tracking_mode") != "relative_1d"):
        return None
    profile = {key: metadata[key] for key in PROFILE_FIELDS}
    if (profile["sample_rate"], profile["block_frames"], profile["one_d_frontend"]) != (
        SAMPLE_RATE, BLOCK_FRAMES, "llap_phase_half_path_v1",
    ):
        raise ValueError(f"{name} has an incompatible 1D frontend")

    bounds = []
    open_trials = {}
    completed = set()
    for row in csv.DictReader(io.StringIO(files["events.csv"])):
        event, trial_id = row["label"], row["note"]
        if event not in ("strum_trial_start", "strum_trial_end", "strum_trial_cancel"):
            continue
        number, _, label = trial_id.partition(":")
        if not number.isdigit() or label not in POSITIVE | NEGATIVE:
            raise ValueError(f"{name} has a malformed trial label")
        frame = int(row["observed_capture_frame"])
        if event == "strum_trial_start":
            if trial_id in open_trials or trial_id in completed:
                raise ValueError(f"{name} has a duplicate trial")
            open_trials[trial_id] = frame
        elif event == "strum_trial_cancel":
            open_trials.pop(trial_id, None)
        else:
            start = open_trials.pop(trial_id)
            if frame - start < SAMPLE_RATE or (bounds and start < bounds[-1][1]):
                raise ValueError(f"{name} has an invalid trial interval")
            # The visual cue reaches the UI just after the timestamped frame boundary.
            bounds.append((start + SAMPLE_RATE // 10, frame, label))
            completed.add(trial_id)

    rows = []
    previous = -1
    for row in csv.DictReader(io.StringIO(files["frames.csv"])):
        frame = int(row["first_frame"])
        if frame <= previous:
            raise ValueError(f"{name} has unordered frames")
        previous = frame
        delta = None
        if (int(row["frame_count"]) == BLOCK_FRAMES and row["one_d_valid"] == "true"
                and row["one_d_channel"] == str(profile["one_d_channel"])):
            delta = 1000 * float(row["one_d_delta_m"])
            if not math.isfinite(delta):
                delta = None
        rows.append((frame, delta))

    trials = []
    position = 0
    for start, end, label in bounds:
        while position < len(rows) and rows[position][0] < start:
            position += 1
        last = position
        while last < len(rows) and rows[last][0] + BLOCK_FRAMES <= end:
            last += 1
        if last - position >= (end - start) // BLOCK_FRAMES - 1:
            trials.append(Trial(label, list(make_windows(rows[position:last]))))
        position = last
    counts = {label: sum(trial.label == label for trial in trials) for label in POSITIVE | NEGATIVE}
    if counts != {"strum_down": 24, "return_up": 8, "idle": 4, "slow": 3, "side": 3, "grip": 3, "touch": 3}:
        print(f"Skipped {name}: too few usable labelled trials ({counts})")
        return None
    return Session(name, metadata["started_utc"], profile, trials)


def make_windows(rows):
    window = deque(maxlen=WINDOW_BLOCKS)
    previous = None
    for sequence, (frame, delta) in enumerate(rows, start=1):
        gap = previous is not None and previous + BLOCK_FRAMES != frame
        previous = frame
        if gap:
            window.clear()
        window.append(delta)
        if len(window) != WINDOW_BLOCKS:
            if gap:
                yield sequence, 0.0, 0.0, 0, True
            continue
        values = [value for value in window if value is not None]
        yield sequence, sum(values), sum(map(abs, values)), len(values), False


def predictions(windows, thresholds):
    travel, coherence, release, sign = thresholds
    latched = False
    quiet_blocks = 0
    last_event = -REFRACTORY_BLOCKS
    for sequence, net, walked, valid, gap in windows:
        if gap:
            quiet_blocks = 0
            continue
        forward = net * sign
        enough_signal = valid >= MIN_VALID_BLOCKS
        if walked <= travel * release or (enough_signal and forward <= -travel):
            quiet_blocks += 1
            if quiet_blocks >= RELEASE_BLOCKS:
                latched = False
        else:
            quiet_blocks = 0
        if (enough_signal and forward >= travel and forward >= coherence * walked
                and not latched and sequence - last_event >= REFRACTORY_BLOCKS):
            last_event = sequence
            latched = True
            yield True


def evaluate(sessions, thresholds):
    tp = fp = fn = exact = total = negative_clips = triggered_negative_clips = 0
    by_class = {label: {"trials": 0, "exact": 0} for label in sorted(POSITIVE | NEGATIVE)}
    for session in sessions:
        for trial in session.trials:
            found = sum(predictions(trial.windows, thresholds))
            expected = int(trial.label in POSITIVE)
            hit = min(found, expected)
            tp += hit
            fn += expected - hit
            fp += found - hit
            exact += found == expected
            total += 1
            if not expected:
                negative_clips += 1
                triggered_negative_clips += found > 0
            by_class[trial.label]["trials"] += 1
            by_class[trial.label]["exact"] += found == expected
    return {
        "event_f1": 2 * tp / max(1, 2 * tp + fp + fn),
        "precision": tp / max(1, tp + fp),
        "recall": tp / max(1, tp + fn),
        "exact_trials": exact,
        "trials": total,
        "false_triggers": fp,
        "missed": fn,
        "negative_trials_with_trigger": triggered_negative_clips,
        "negative_trials": negative_clips,
        "by_prompt": by_class,
    }


def fit(sessions):
    candidates = itertools.product(
        (4.0, 6.0, 8.0, 10.0, 12.0, 14.0, 16.0, 20.0, 24.0, 30.0, 36.0, 48.0),
        (0.60, 0.70, 0.80, 0.90, 0.95),
        (0.35, 0.45, 0.60),
        (1, -1),
    )

    def rank(parameters):
        metric = evaluate(sessions, parameters)
        return metric["event_f1"], metric["exact_trials"], -metric["false_triggers"]

    return max(candidates, key=rank)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", type=Path, nargs="+", help="Export ZIPs or session folders")
    parser.add_argument("--output", type=Path, required=True, help="Destination for the app model JSON")
    args = parser.parse_args()
    try:
        sessions = {}
        for export in args.exports:
            for name, files in files_from(export):
                if RECORD_FILES <= files.keys():
                    session = read_session(name, files)
                    if session is not None:
                        # The same recording can appear in several cumulative exports.
                        sessions.setdefault(session.started, session)
        ordered = sorted(sessions.values(), key=lambda session: session.started)
        if len(ordered) < 6:
            raise ValueError(f"Need six complete labelled recordings; found {len(ordered)}")
        if any(item.profile != ordered[0].profile for item in ordered):
            raise ValueError("Recordings have different audio profiles; export a matching group")
        training, validation = ordered[:-1], ordered[-1:]
        thresholds = fit(training)
        fitted = evaluate(validation, thresholds)
        report = {
            "train_sessions": [item.name for item in training],
            "validation_session": validation[0].name,
            "training": evaluate(training, thresholds),
            "held_out": fitted,
            "held_out_demo_rules": evaluate(validation, (12.0, 0.80, 0.45, 1)),
        }
        print(json.dumps(report, indent=2))
        if fitted["recall"] == 0:
            raise ValueError("The fitted model detected no held-out strums")
        model = {
            "version": 3,
            "profile": ordered[0].profile,
            "travel_mm": thresholds[0],
            "coherence": thresholds[1],
            "release_ratio": thresholds[2],
            "down_sign": thresholds[3],
            "evaluation": report,
        }
        with args.output.with_suffix(args.output.suffix + ".tmp").open("w", encoding="utf-8") as handle:
            json.dump(model, handle, indent=2)
            handle.write("\n")
        args.output.with_suffix(args.output.suffix + ".tmp").replace(args.output)
        print(f"Model saved to {args.output}")
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"Training failed: {error}\n")


if __name__ == "__main__":
    main()
