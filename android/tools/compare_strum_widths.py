#!/usr/bin/env python3
"""Select CNN width and threshold by session cross-validation before reporting the holdout."""
import argparse
import json
from pathlib import Path

import numpy as np

from prune_strum_cnn import write_fixture
from train_strum import files_from, read_session
from train_strum_cnn import evaluate, examples, scores, train_checkpoints


def assess(group, params):
    return scores([trial[:3] for trial in group], params), [trial[3] for trial in group]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("exports", type=Path, nargs="+")
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--widths", nargs="+", type=int, choices=(12, 24, 48), default=[12, 24, 48])
    parser.add_argument("--epochs", nargs="+", type=int, default=[180])
    args = parser.parse_args()
    widths = sorted(set(args.widths))
    epochs = sorted(set(args.epochs))
    if epochs[0] < 1:
        parser.error("Epoch count must be positive")
    original = json.loads(args.original.read_text())
    train_ids = original["evaluation"]["train_sessions"]
    test_id = original["evaluation"]["validation_session"]
    groups = {}
    for path in args.exports:
        for name, data in files_from(path):
            if name in {*train_ids, test_id}:
                record = read_session(name, data)
                if record is None or record.profile != original["profile"]:
                    parser.error(f"Invalid session: {name}")
                _, groups[name] = examples(name, data, include_reverse=True)
    if not ({*train_ids, test_id} <= groups.keys()):
        parser.error("Missing training or held-out session")

    train_group = [trial for name in train_ids for trial in groups[name]]
    test = groups[test_id]
    args.output_dir.mkdir(parents=True, exist_ok=True)
    baseline = [np.asarray(original[k], dtype=np.float32) for k in ("filters", "conv_bias", "dense")]
    baseline.append(np.array([original["offset"]], dtype=np.float32))
    predictions, reverse = assess(test, baseline)
    reference = predictions
    report = {"train_sessions": train_ids, "held_out_session": test_id, "original": evaluate(predictions, original["threshold"]),
              "original_with_gate": evaluate(predictions, original["threshold"], reverse), "candidates": {}}
    original["event_gate"] = "reversal_or_500ms"
    original["evaluation"]["held_out_with_gate"] = report["original_with_gate"]
    (args.output_dir / "strum_cnn_12_gated.json").write_text(json.dumps(original, separators=(",", ":")) + "\n")
    candidates = {}
    for width in widths:
        by_epoch = {epoch: ([], []) for epoch in epochs}
        for holdout in train_ids:
            fold_train = [trial[:3] for name in train_ids if name != holdout for trial in groups[name]]
            for epoch, params in train_checkpoints(fold_train, epochs, filters_count=width).items():
                fold_scores, fold_directions = assess(groups[holdout], params)
                by_epoch[epoch][0].extend(fold_scores)
                by_epoch[epoch][1].extend(fold_directions)
        for epoch, (preds, directions) in by_epoch.items():
            def rank(threshold):
                stats = evaluate(preds, threshold, directions)
                return stats["event_f1"], -stats["negative_cues_triggered"], -stats["false_triggers"]

            threshold = max(np.arange(0.20, 0.96, 0.025).tolist(), key=rank)
            crossval = evaluate(preds, threshold, directions)
            print(f"{width} filters, {epoch} epochs: threshold {threshold:.3f}, CV F1 {crossval['event_f1']:.4f}", flush=True)
            candidates[width, epoch] = threshold, crossval

    selected, selected_epoch = max(candidates, key=lambda pair: (candidates[pair][1]["event_f1"], -pair[0], -pair[1]))
    report["selected_filters"] = selected
    report["selected_epochs"] = selected_epoch
    for width in widths:
        checkpoints = train_checkpoints([trial[:3] for trial in train_group], epochs, filters_count=width)
        for epoch, params in checkpoints.items():
            threshold, crossval = candidates[width, epoch]
            predictions, reverse = assess(test, params)
            heldout = evaluate(predictions, threshold, reverse)
            name = str(width) if epochs == [180] else f"{width}e{epoch}"
            train_predictions, train_reverse = assess(train_group, params)
            report["candidates"][name] = {
                "filters": width, "epochs": epoch, "threshold": threshold, "cross_validation": crossval,
                "training": evaluate(train_predictions, threshold, train_reverse), "held_out": heldout,
            }
            model = {
                "version": 4, "profile": original["profile"], "event_gate": "reversal_or_500ms",
                "threshold": threshold, "filters": params[0].tolist(), "conv_bias": params[1].tolist(),
                "dense": params[2].tolist(), "offset": float(params[3][0]),
                "evaluation": {"train_sessions": train_ids, "validation_session": test_id, **report["candidates"][name]},
            }
            (args.output_dir / f"strum_cnn_{name}_gated_tuned.json").write_text(json.dumps(model, separators=(",", ":")) + "\n")
            write_fixture(args.output_dir / f"windows_{name}.bin", [trial[:3] for trial in test], reference, predictions)
    (args.output_dir / "strum_cnn_widths.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
