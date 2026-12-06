#!/usr/bin/env python3
"""Remove whole STRUM convolution filters and their corresponding readout weights."""
import argparse
import json
import struct
from pathlib import Path

import numpy as np

from train_strum import files_from, read_session
from train_strum_cnn import KERNEL, STRIDE, WINDOW, evaluate, examples, scores, sigmoid

TARGETS = (20, 30, 40, 50, 60, 70, 80)


def compact(params, channels):
    filters, bias, dense, offset = params
    return [filters[channels], bias[channels], dense.reshape(-1, len(filters))[:, channels].flatten(), offset]


def add_trial_metrics(result):
    tp = result["hits"]
    fn = result["missed"]
    fp = result["negative_cues_triggered"]
    tn = result["negative_cues"] - fp
    result["trial_accuracy"] = (tp + tn) / max(1, tp + fn + fp + tn)
    result["trial_f1"] = 2 * tp / max(1, 2 * tp + fn + fp)
    return result


def rank_channels(params, training, threshold, minimum, reversals, ignore_duplicates=False):
    # Greedy backward elimination using training sessions only.
    active = list(range(len(params[0])))
    chosen = {len(active): active}
    # Channel contributions add linearly after ReLU. Cache each filter's contribution
    # to avoid recomputing convolutions for every removal candidate.
    filters, bias, dense, offset = params
    readout = dense.reshape(-1, len(filters))
    contributions = [
        (np.einsum("nxf,xf->nf", np.maximum(patches @ filters.T + bias, 0), readout), valid, label)
        for patches, valid, label in training
    ]

    while len(active) > minimum:
        candidates = [sorted(set(active) - {channel}) for channel in active]

        def rank(channels):
            predictions = [
                (np.where(valid, sigmoid(values[:, channels].sum(axis=1) + offset[0]), 0), label)
                for values, valid, label in contributions
            ]
            result = evaluate(predictions, threshold, reversals)
            if ignore_duplicates:
                return add_trial_metrics(result)["trial_f1"], -result["negative_cues_triggered"]
            return result["event_f1"], -result["false_triggers"]

        active = max(candidates, key=rank)
        chosen[len(active)] = active
    return chosen


def write_fixture(path, test, reference, variant):
    with path.open("wb") as stream:
        for (patches, valid, _), (base, _), (pruned, _) in zip(test, reference, variant):
            for i in np.flatnonzero(valid)[::8]:
                window = np.empty(WINDOW)
                for j, patch in enumerate(patches[i]):
                    window[j * STRIDE : j * STRIDE + KERNEL] = patch
                stream.write(struct.pack(f">{WINDOW + 2}d", *window, base[i], pruned[i]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("exports", type=Path, nargs="+")
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--targets", type=int, nargs="+", default=TARGETS, choices=range(1, 100), metavar="PERCENT")
    parser.add_argument("--ignore-duplicates", action="store_true", help="Rank removal candidates by trial-level F1")
    args = parser.parse_args()
    original = json.loads(args.model.read_text())
    params = [np.array(original[key], dtype=np.float32) for key in ("filters", "conv_bias", "dense")]
    params.append(np.array([original["offset"]], dtype=np.float32))
    threshold = original["threshold"]
    gated = original.get("event_gate") == "reversal_or_500ms"
    training_ids = set(original["evaluation"]["train_sessions"])
    test_id = original["evaluation"]["validation_session"]
    sets = {}
    for path in args.exports:
        for name, files in files_from(path):
            if name not in training_ids | {test_id}:
                continue
            session = read_session(name, files)
            if session is None or session.profile != original["profile"]:
                parser.error(f"Invalid recording or audio profile mismatch for {name}")
            _, sets[name] = examples(name, files, include_reverse=gated)
    if not (training_ids | {test_id}) <= sets.keys():
        parser.error("Missing an original training or test recording")
    train_group = [trial for name in sorted(training_ids) for trial in sets[name]]
    test_group = sets[test_id]
    training = [trial[:3] for trial in train_group]
    test = [trial[:3] for trial in test_group]
    train_reverse = [trial[3] for trial in train_group] if gated else None
    test_reverse = [trial[3] for trial in test_group] if gated else None
    total = len(params[0])
    targets = {percent: max(1, round(total * (100 - percent) / 100)) for percent in sorted(set(args.targets))}
    channels_by_count = rank_channels(params, training, threshold, min(targets.values()), train_reverse, args.ignore_duplicates)
    reference = scores(test, params)
    report = {
        "train_sessions": sorted(training_ids), "validation_session": test_id,
        "pruning_metric": "trial_f1" if args.ignore_duplicates else "event_f1", "results": {},
    }
    args.output_dir.mkdir(parents=True, exist_ok=True)
    for percent, count in [(0, total), *targets.items()]:
        channels = channels_by_count[count]
        kept = compact(params, channels)
        evaluation = add_trial_metrics(evaluate(scores(training, kept), threshold, train_reverse))
        predictions = scores(test, kept)
        row = {
            "filters_remaining": count,
            "actual_pruned_percent": 100 * (total - count) / total,
            "kept_filter_indices": channels,
            "training": evaluation,
            "held_out": add_trial_metrics(evaluate(predictions, threshold, test_reverse)),
        }
        if percent:
            model = {key: original[key] for key in ("version", "profile", "threshold", "offset", "event_gate") if key in original}
            model.update(zip(("filters", "conv_bias", "dense"), [p.tolist() for p in kept[:3]]))
            row["compact_model_bytes"] = len(json.dumps(model, separators=(",", ":")).encode())
            model["pruning"] = {"target_percent": percent, "original_filters": total, "filters_remaining": count}
            model["evaluation"] = {"train_sessions": sorted(training_ids), "validation_session": test_id, **row}
            (args.output_dir / f"strum_cnn_pruned_{percent}.json").write_text(json.dumps(model, separators=(",", ":")) + "\n")
            write_fixture(args.output_dir / f"windows_{percent}.bin", test, reference, predictions)
        else:
            row["compact_model_bytes"] = len(json.dumps(
                {k: v for k, v in original.items() if k != "evaluation"}, separators=(",", ":"),
            ).encode())
        report["results"][str(percent)] = row
        print(percent, count, round(row["held_out"][report["pruning_metric"]], 4), row["held_out"]["hits"],
              row["held_out"]["false_triggers"], row["held_out"]["negative_cues_triggered"], flush=True)
    (args.output_dir / "strum_pruning_accuracy.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
