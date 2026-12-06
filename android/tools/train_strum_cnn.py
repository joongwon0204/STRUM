#!/usr/bin/env python3
"""Train a small causal 1D CNN from STRUM's session-level splits. Requires NumPy."""
import argparse
import csv
import io
import json
from pathlib import Path

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view

from train_strum import BLOCK_FRAMES, SAMPLE_RATE, files_from, read_session

WINDOW = 75
KERNEL = 9
STRIDE = 3
STEP = 3
FILTERS = 12
SCALE = 2.0
MIN_VALID = 60
REFRACTORY = 6


def examples(name, files, include_reverse=False):
    metadata = json.loads(files["metadata.json"])
    rows = {}
    for row in csv.DictReader(io.StringIO(files["frames.csv"])):
        if row["one_d_valid"] == "true" and int(row["frame_count"]) == BLOCK_FRAMES:
            value = float(row["one_d_delta_m"]) * 1000
            if np.isfinite(value):
                rows[int(row["first_frame"])] = value
    starts = {}
    trials = []
    for row in csv.DictReader(io.StringIO(files["events.csv"])):
        label, frame = row["note"], int(row["observed_capture_frame"])
        if row["label"] == "strum_trial_start":
            starts[label] = frame
        elif row["label"] == "strum_trial_cancel":
            starts.pop(label, None)
        elif row["label"] == "strum_trial_end":
            # Allow movement already in progress at the visual transition.
            start = starts.pop(label) - 14 * BLOCK_FRAMES
            indexes = range(start - (WINDOW - 1) * BLOCK_FRAMES, frame, BLOCK_FRAMES)
            values = np.array([rows.get(i, np.nan) for i in indexes], dtype=np.float32)
            windows = sliding_window_view(values, WINDOW)[::STEP]
            good = np.isfinite(windows).sum(axis=1) >= MIN_VALID
            x = np.clip(np.nan_to_num(windows) / SCALE, -6, 6)
            patches = sliding_window_view(x, KERNEL, axis=1)[:, ::STRIDE].copy()
            trial = (patches, good, label.split(":", 1)[1])
            if include_reverse:
                recent = windows[:, -10:]
                reverse = (np.isfinite(recent).sum(axis=1) >= 8) & (np.nansum(recent, axis=1) <= -1.0)
                trial += (reverse,)
            trials.append(trial)
    return metadata["started_utc"], trials


def sigmoid(logits):
    return 1 / (1 + np.exp(-np.clip(logits, -30, 30)))


def logits(x, params):
    filters, bias, dense, offset = params
    return np.maximum(x @ filters.T + bias, 0).reshape(len(x), -1) @ dense + offset[0]


def train(trials, seed=19, filters_count=FILTERS):
    return train_checkpoints(trials, (180,), seed, filters_count)[180]


def train_checkpoints(trials, epochs, seed=19, filters_count=FILTERS, *, initial_params=None, learning_rate=0.008):
    """Capture independent weights at each requested training checkpoint."""
    milestones = set(epochs)
    if not milestones or min(milestones) < 1:
        raise ValueError("Training checkpoints must be positive epochs")
    snapshots = {}
    rng = np.random.default_rng(seed)
    trials = list(trials)
    rng.shuffle(trials)
    size = 1 + (WINDOW - KERNEL) // STRIDE
    params = [
        rng.normal(0, 0.30, (filters_count, KERNEL)).astype(np.float32),
        np.zeros(filters_count, dtype=np.float32),
        rng.normal(0, 0.04, size * filters_count).astype(np.float32),
        np.array([-1.0], dtype=np.float32),
    ]
    if initial_params is not None:
        params = [weights.copy() for weights in initial_params]
        filters_count = len(params[0])
    patches = np.concatenate([x for x, _, _ in trials])
    valid = np.concatenate([good for _, good, _ in trials])
    labels = np.array([kind == "strum_down" for _, _, kind in trials], dtype=np.float32)
    bounds = np.cumsum([0] + [len(x) for x, _, _ in trials])
    first = [np.zeros_like(p) for p in params]
    second = [np.zeros_like(p) for p in params]
    for epoch in range(1, max(milestones) + 1):
        scores = logits(patches, params)
        scores[~valid] = -np.inf
        # Per-cue labels describe a whole movement. Train on the highest-scoring window in each cue.
        chosen = np.array([a + scores[a:b].argmax() for a, b in zip(bounds[:-1], bounds[1:])])
        keep = valid[chosen]
        x = patches[chosen[keep]]
        filters, bias, dense, offset = params
        before_relu = x @ filters.T + bias
        flat = np.maximum(before_relu, 0).reshape(len(x), -1)
        error = (sigmoid(flat @ dense + offset[0]) - labels[keep]) / len(x)
        upstream = (error[:, None] * dense).reshape(before_relu.shape) * (before_relu > 0)
        grad = [
            upstream.reshape(-1, filters_count).T @ x.reshape(-1, KERNEL) + 0.002 * filters,
            upstream.sum(axis=(0, 1)),
            flat.T @ error + 0.002 * dense,
            np.array([error.sum()]),
        ]
        for i, v in enumerate(params):
            first[i] *= 0.9
            first[i] += 0.1 * grad[i]
            second[i] *= 0.999
            second[i] += 0.001 * grad[i] ** 2
            v -= learning_rate * (first[i] / (1 - 0.9**epoch)) / (np.sqrt(second[i] / (1 - 0.999**epoch)) + 1e-8)
        if epoch in milestones:
            snapshots[epoch] = [weights.copy() for weights in params]
    return snapshots


def scores(trials, params):
    return [(np.where(good, sigmoid(logits(x, params)), 0), kind) for x, good, kind in trials]


def evaluate(predictions, threshold, reversals=None):
    hits = misses = false = negatives = negative_cues = 0
    by_prompt = {}
    for trial_index, (probs, kind) in enumerate(predictions):
        reverse = None if reversals is None else reversals[trial_index]
        count = 0
        armed = True
        last = -REFRACTORY
        allow_again = True
        reversing = False
        for i, p in enumerate(probs):
            if reverse is not None:
                if (not reversing and reverse[i]) or i - last >= 16:
                    allow_again = True
                reversing = bool(reverse[i])
            if p <= threshold * 0.55:
                armed = True
            if armed and allow_again and p >= threshold and i - last >= (1 if reverse is not None else REFRACTORY):
                count += 1
                last = i
                armed = False
                allow_again = reverse is None
        positive = kind == "strum_down"
        hit = int(positive and count > 0)
        hits += hit
        misses += positive - hit
        false += count - hit
        negatives += not positive
        negative_cues += not positive and count > 0
        prompt = by_prompt.setdefault(kind, {"trials": 0, "exact": 0, "false": 0})
        prompt["trials"] += 1
        prompt["exact"] += count == int(positive)
        prompt["false"] += count - hit
    return {"event_f1": 2 * hits / max(1, 2 * hits + misses + false), "hits": hits, "missed": misses,
            "false_triggers": false, "negative_cues_triggered": negative_cues, "negative_cues": negatives,
            "by_prompt": by_prompt}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", nargs="+", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    sessions = {}
    for path in args.exports:
        for name, files in files_from(path):
            session = read_session(name, files)
            if session:
                started, trials = examples(name, files)
                sessions[started] = (session, trials)
    ordered = [sessions[key] for key in sorted(sessions)]
    if len(ordered) < 6 or any(entry[0].profile != ordered[0][0].profile for entry in ordered):
        parser.error("Need six complete recordings with matching audio settings")
    training, held_out = ordered[:-1], ordered[-1]
    fold_scores = []
    for i, (_, trial_set) in enumerate(training):
        other = [trial for j, (_, group) in enumerate(training) if i != j for trial in group]
        fold_scores.extend(scores(trial_set, train(other)))
    def rank(value):
        stats = evaluate(fold_scores, value)
        return (stats["event_f1"], -stats["false_triggers"])
    threshold = max(np.arange(0.3, 0.96, 0.025).tolist(), key=rank)
    params = train([trial for _, group in training for trial in group])
    report = {
        "train_sessions": [entry[0].name for entry in training],
        "validation_session": held_out[0].name,
        "cross_validation": evaluate(fold_scores, threshold),
        "held_out": evaluate(scores(held_out[1], params), threshold),
    }
    print(json.dumps(report, indent=2))
    model = {"version": 4, "profile": held_out[0].profile, "threshold": threshold,
             "filters": params[0].tolist(), "conv_bias": params[1].tolist(), "dense": params[2].tolist(),
             "offset": float(params[3][0]), "evaluation": report}
    args.output.write_text(json.dumps(model, indent=2) + "\n")


if __name__ == "__main__":
    main()
