#!/usr/bin/env python3
"""Fine-tune existing compact STRUM CNNs, selecting duration and threshold on training sessions."""
import argparse
import json
from pathlib import Path

import numpy as np

from compare_strum_widths import assess
from prune_strum_cnn import add_trial_metrics, compact, rank_channels, write_fixture
from train_strum import files_from, read_session
from train_strum_cnn import evaluate, examples, train_checkpoints

BASE_EPOCHS = (120, 150, 180)
TARGETS = (20, 30, 40, 50, 60, 70)
TUNE_EPOCHS = (15, 30, 60)
TUNE_RATE = 0.0015


def params_from(model):
    return [np.asarray(model[k], dtype=np.float32) for k in ("filters", "conv_bias", "dense")] + [
        np.array([model["offset"]], dtype=np.float32)
    ]


def metrics(predictions, threshold, directions):
    return add_trial_metrics(evaluate(predictions, threshold, directions))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline_dir", type=Path)
    parser.add_argument("pruning_dir", type=Path)
    parser.add_argument("exports", type=Path, nargs="+")
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    bases = {e: json.loads((args.baseline_dir / f"strum_cnn_12e{e}_gated_tuned.json").read_text()) for e in BASE_EPOCHS}
    baseline = bases[120]
    eval_config = baseline["evaluation"]
    train_ids = eval_config["train_sessions"]
    test_id = eval_config["validation_session"]
    if len(set(train_ids)) != 5 or test_id in train_ids:
        parser.error("Expected five distinct training sessions and one held-out session")
    groups = {}
    for path in args.exports:
        for name, data in files_from(path):
            if name in {*train_ids, test_id}:
                record = read_session(name, data)
                if record is None or record.profile != baseline["profile"]:
                    parser.error(f"Invalid recording: {name}")
                _, groups[name] = examples(name, data, include_reverse=True)
    if not ({*train_ids, test_id} <= groups.keys()):
        parser.error("The original six recordings are required")
    for model in bases.values():
        if model["profile"] != baseline["profile"] or model["evaluation"]["train_sessions"] != train_ids or model["evaluation"]["validation_session"] != test_id:
            parser.error("Baseline models have incompatible splits or profiles")

    results = {epoch: {p: {e: ([], []) for e in TUNE_EPOCHS} for p in TARGETS} for epoch in BASE_EPOCHS}
    # Each fold independently trains and prunes before scoring its unseen session.
    for held in train_ids:
        training = [trial for name in train_ids if name != held for trial in groups[name]]
        samples = [trial[:3] for trial in training]
        by_epoch = train_checkpoints(samples, BASE_EPOCHS, filters_count=12)
        for epoch, params in by_epoch.items():
            kept_counts = {p: round(12 * (100 - p) / 100) for p in TARGETS}
            reverse = [trial[3] for trial in training]
            # Use a fixed score threshold in fold pruning so the fold being predicted cannot influence it.
            channels = rank_channels(params, samples, 0.5, min(kept_counts.values()), reverse, ignore_duplicates=True)
            for percent, count in kept_counts.items():
                initial = compact(params, channels[count])
                for after, tuned in train_checkpoints(samples, TUNE_EPOCHS, initial_params=initial, learning_rate=TUNE_RATE).items():
                    predictions, directions = assess(groups[held], tuned)
                    results[epoch][percent][after][0].extend(predictions)
                    results[epoch][percent][after][1].extend(directions)
        print(f"Cross-validation completed for {held}", flush=True)

    args.output_dir.mkdir(parents=True, exist_ok=True)
    test = groups[test_id]
    training = [trial[:3] for name in train_ids for trial in groups[name]]
    report = {"train_sessions": train_ids, "validation_session": test_id, "learning_rate": TUNE_RATE, "results": {}}
    for epoch, variants in results.items():
        for percent, checkpoints in variants.items():
            best = None
            for after, (preds, directions) in checkpoints.items():
                for threshold in np.arange(0.20, 0.96, 0.025).tolist():
                    stat = metrics(preds, threshold, directions)
                    rank = (stat["trial_f1"], -stat["negative_cues_triggered"], -after)
                    if best is None or rank > best[0]:
                        best = (rank, after, threshold, stat)
            _, after, threshold, crossval = best
            name = f"e{epoch}_p{percent}"
            model = json.loads((args.pruning_dir / f"strum_cnn_12e{epoch}_pruned_{percent}.json").read_text())
            initial = params_from(model)
            params = train_checkpoints(training, (after,), initial_params=initial, learning_rate=TUNE_RATE)[after]
            prior, directions = assess(test, initial)
            predictions, _ = assess(test, params)
            heldout = metrics(predictions, threshold, directions)
            row = {"base_epochs": epoch, "target_pruned_percent": percent, "filters_remaining": len(initial[0]),
                   "additional_epochs": after, "threshold_before": model["threshold"], "threshold_after": threshold,
                   "held_out_before": metrics(prior, model["threshold"], directions), "held_out_after": heldout,
                   "held_out_after_fixed_threshold": metrics(predictions, model["threshold"], directions),
                   "cross_validation": crossval}
            report["results"][name] = row
            model.update(zip(("filters", "conv_bias", "dense"), [p.tolist() for p in params[:3]]))
            model.update(threshold=threshold, offset=float(params[3][0]),
                         evaluation={"train_sessions": train_ids, "validation_session": test_id, **row})
            (args.output_dir / f"strum_cnn_12{name}_finetuned.json").write_text(json.dumps(model, separators=(",", ":")) + "\n")
            write_fixture(args.output_dir / f"windows_ft_{name}.bin", [trial[:3] for trial in test], prior, predictions)
            print(name, after, round(row["held_out_before"]["trial_accuracy"], 4),
                  round(heldout["trial_accuracy"], 4), heldout["hits"], heldout["negative_cues_triggered"], flush=True)
    (args.output_dir / "accuracy.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
