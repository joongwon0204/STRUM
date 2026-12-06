#!/usr/bin/env python3
"""Export a post-training INT8 STRUM CNN and compare both models on the same holdout."""
import argparse
import json
import struct
from pathlib import Path

import numpy as np

from train_strum import files_from, read_session
from train_strum_cnn import KERNEL, STRIDE, WINDOW, evaluate, examples, scores, sigmoid

SHIFT = 20


def quantize(value, scale):
    return np.clip(np.floor(value / scale + 0.5), -127, 127).astype(np.int32)


def quantized_model(model, params, training):
    filters, bias, dense, offset = params
    # The input already has a fixed [-6, 6] range. Calibrate the ReLU range on training only.
    input_scale = 6 / 127
    kernel_scale = max(float(np.abs(filters).max()) / 127, 1e-9)
    dense_scale = max(float(np.abs(dense).max()) / 127, 1e-9)
    activations = np.concatenate([
        np.maximum(patches[valid] @ filters.T + bias, 0).ravel()
        for patches, valid, _ in training
    ])
    relu_scale = max(float(np.quantile(activations, 0.9999)) / 127, 1e-9)
    return {
        "version": 5,
        "profile": model["profile"],
        "threshold": model["threshold"],
        "filters": quantize(filters, kernel_scale).tolist(),
        "conv_bias": np.floor(bias / (input_scale * kernel_scale) + 0.5).astype(int).tolist(),
        "dense": quantize(dense, dense_scale).tolist(),
        "multiplier": round(input_scale * kernel_scale / relu_scale * (1 << SHIFT)),
        "logit_scale": relu_scale * dense_scale,
        "offset": float(offset[0]),
    }


def int8_scores(patches, model):
    x = quantize(patches, 6 / 127)
    acc = x @ np.asarray(model["filters"], dtype=np.int32).T + model["conv_bias"]
    relu = np.clip((np.maximum(acc, 0) * model["multiplier"] + (1 << (SHIFT - 1))) >> SHIFT, 0, 127)
    logits = relu.reshape(len(x), -1) @ model["dense"]
    return sigmoid(model["offset"] + logits * model["logit_scale"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("exports", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--benchmark-input", type=Path)
    args = parser.parse_args()
    model = json.loads(args.model.read_text())
    params = [np.array(model[k], dtype=np.float32) for k in ("filters", "conv_bias", "dense")] + [
        np.array([model["offset"]], dtype=np.float32)
    ]
    evaluation = model["evaluation"]
    training_ids = set(evaluation["train_sessions"])
    held_out_id = evaluation["validation_session"]
    sets = {}
    for export in args.exports:
        for name, files in files_from(export):
            session = read_session(name, files)
            if session and (name in training_ids or name == held_out_id):
                if session.profile != model["profile"]:
                    parser.error(f"Audio profile mismatch for {name}")
                _, sets[name] = examples(name, files)
    if not (training_ids | {held_out_id}) <= sets.keys():
        parser.error("Missing one or more original training or holdout sessions")
    training = [trial for name in sorted(training_ids) for trial in sets[name]]
    test = sets[held_out_id]
    quantized = quantized_model(model, params, training)
    float_predictions = scores(test, params)
    int_predictions = [(np.where(valid, int8_scores(x, quantized), 0), kind) for x, valid, kind in test]
    report = {
        "validation_session": held_out_id,
        "float": evaluate(float_predictions, model["threshold"]),
        "int8": evaluate(int_predictions, model["threshold"]),
        "max_probability_error": float(max(np.abs(p - q).max() for (p, _), (q, _) in zip(float_predictions, int_predictions))),
    }
    quantized["evaluation"] = report
    args.output.write_text(json.dumps(quantized, separators=(",", ":")) + "\n")
    if args.benchmark_input:
        # Exact floating-point inputs and expected scores for checking the Android implementation.
        with args.benchmark_input.open("wb") as stream:
            for (patches, valid, _), (floats, _), (ints, _) in zip(test, float_predictions, int_predictions):
                for i in np.flatnonzero(valid)[::8]:
                    window = np.empty(WINDOW)
                    for start, patch in enumerate(patches[i]):
                        window[start * STRIDE : start * STRIDE + KERNEL] = patch
                    stream.write(struct.pack(f">{WINDOW + 2}d", *window, floats[i], ints[i]))
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
