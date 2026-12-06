#!/usr/bin/env python3
"""Summarise guided instruction windows, without treating them as measured actions."""
import argparse
import bisect
import csv
import json
import math
import statistics
from pathlib import Path


def median(values):
    values = [v for v in values if math.isfinite(v)]
    return statistics.median(values) if values else None


def ratio_db(value, reference):
    if value is None or reference is None or value <= 0 or reference <= 0:
        return None
    return 10 * math.log10(value / reference)


def candidate(contrasts, complete):
    """Require repeated selective attenuation. This is a hypothesis, not verified mapping."""
    if not complete or len(contrasts) != 2:
        return None
    for ch in (0, 1):
        if all(len(v) == 2 and all(x is not None for x in v)
               and v[ch] <= -6 and v[ch] - v[1 - ch] <= -6 for v in contrasts):
            return ch
    return None


def analyse(directory):
    metadata = json.loads((directory / 'metadata.json').read_text())
    rate = metadata['sample_rate']
    with (directory / 'events.csv').open(newline='') as f:
        events = list(csv.DictReader(f))
    complete = metadata.get('complete', False) and any(e['label'] == 'guided_protocol_complete' for e in events)
    phases, opened = [], None
    for e in events:
        if e['label'] == 'guided_phase_begin':
            if opened is not None:
                raise ValueError('Overlapping guided phases')
            opened = e
        elif e['label'] == 'guided_phase_end':
            if opened is None or opened['note'] != e['note']:
                raise ValueError('Unmatched guided phase boundary')
            start, end = int(opened['observed_capture_frame']), int(e['observed_capture_frame'])
            if end <= start:
                raise ValueError('Empty guided phase')
            phases.append({'id': e['note'], 'start_frame': start, 'end_frame': end,
                           'start_ns': int(opened['boottime_ns']), 'end_ns': int(e['boottime_ns'])})
            opened = None
    if not phases:
        raise ValueError('No completed guided windows; run the guided screen first')
    ids = [p['id'] for p in phases]
    if len(set(ids)) != len(ids):
        raise ValueError('Duplicate phase identifiers')
    expected = ['quiet_before', 'top_cover_1', 'release_top_1', 'bottom_cover_1', 'release_bottom_1',
                'top_cover_2', 'release_top_2', 'bottom_cover_2', 'quiet_motion_before', 'hand_motion', 'quiet_after']
    if metadata.get('note', '').startswith('guided_motion_v1'):
        expected = ['quiet_motion_before', 'hand_motion', 'quiet_after']
    if complete and ids != expected:
        raise ValueError('Completed session has unexpected guided phases')
    # One second for user reaction plus a further quarter-second for CIC/LEVD settling.
    trim_start = math.ceil(rate * 1.25)
    trim_end = math.ceil(rate * 0.25)
    starts = [p['start_frame'] + trim_start for p in phases]
    summaries = [{**p, 'channels': [{'raw': [], 'step': [], 'used': []} for _ in range(metadata['channels'])], 'gyro': []} for p in phases]

    def index_at(frame):
        i = bisect.bisect_right(starts, frame) - 1
        if i < 0 or frame >= phases[i]['end_frame'] - trim_end:
            return None
        return i

    def consume(frame, channel, tones, used):
        i = index_at(frame)
        if i is None:
            return
        target = summaries[i]['channels'][channel]
        target['raw'].append(sum(abs(z) ** 2 for z in tones.values()))
        target['used'].append(used)
        old = previous.get(channel)
        if old is not None and old[0] == frame - metadata['block_frames'] and old[2] == i and old[1].keys() == tones.keys():
            target['step'].append(sum(abs(tones[t] - old[1][t]) ** 2 for t in tones))
        previous[channel] = (frame, tones, i)

    previous = {}
    group = None
    tones, used = {}, 0
    with (directory / 'baseband.csv').open(newline='') as f:
        for row in csv.DictReader(f):
            key = (int(row['first_frame']), int(row['channel']))
            if group is not None and key != group:
                consume(*group, tones, used)
                tones, used = {}, 0
            group = key
            tones[int(row['tone'])] = complex(float(row['raw_i']), float(row['raw_q']))
            used = int(row['used_tones'])
        if group is not None:
            consume(*group, tones, used)
    imu = directory / 'imu.csv'
    if imu.exists():
        with imu.open(newline='') as f:
            for row in csv.DictReader(f):
                if int(row['sensor_type']) != 4:
                    continue
                ns = int(row['boottime_ns'])
                for p in summaries:
                    if p['start_ns'] + 1_250_000_000 <= ns < p['end_ns'] - 250_000_000:
                        p['gyro'].append(math.sqrt(sum(float(row[k]) ** 2 for k in ('x', 'y', 'z'))))
                        break
    output = []
    for p in summaries:
        channels = []
        for ch in p['channels']:
            channels.append({'blocks': len(ch['raw']), 'median_carrier_power': median(ch['raw']),
                             'median_complex_step_power': median(ch['step']), 'median_used_tones': median(ch['used'])})
        ordered = sorted(p['gyro'])
        output.append({'id': p['id'], 'start_s': p['start_frame'] / rate, 'end_s': p['end_frame'] / rate,
                       'channels': channels, 'gyro_p95_rad_s': ordered[int((len(ordered) - 1) * .95)] if ordered else None})
    by_id = {p['id']: p for p in output}
    contrasts = []
    for cover, reference in [('top_cover_1', 'quiet_before'), ('bottom_cover_1', 'release_top_1'),
                             ('top_cover_2', 'release_bottom_1'), ('bottom_cover_2', 'release_top_2')]:
        if cover in by_id and reference in by_id:
            values = [ratio_db(c['median_carrier_power'], r['median_carrier_power'])
                      for c, r in zip(by_id[cover]['channels'], by_id[reference]['channels'])]
            contrasts.append({'cover': cover, 'reference': reference, 'carrier_power_change_db': values})
    motion = {}
    if 'hand_motion' in by_id:
        for ref in ['quiet_motion_before', 'quiet_after']:
            if ref in by_id:
                motion[ref] = [ratio_db(c['median_complex_step_power'], r['median_complex_step_power'])
                               for c, r in zip(by_id['hand_motion']['channels'], by_id[ref]['channels'])]
    hypotheses = {side: candidate([r['carrier_power_change_db'] for r in contrasts if r['cover'].startswith(side)], complete)
                  for side in ['top', 'bottom']}
    return {'session': directory.name, 'protocol_complete': complete,
            'settings': {k: metadata.get(k) for k in ['audio_source', 'requested_input_layout', 'media_volume', 'digital_amplitude', 'output_logical_channel']},
            'instruction_times_are_ground_truth': False, 'mapping_verified': False,
            'selective_attenuation_candidates': hypotheses, 'occlusion_contrasts': contrasts,
            'motion_complex_step_change_db': motion, 'windows': output,
            'method': 'Median sum of raw carrier I/Q power or consecutive-block complex I/Q difference power; trim 1.25s at start and 0.25s at end. Candidate requires >=6dB attenuation and >=6dB channel selectivity in both repeats; thresholds are diagnostic heuristics.',
            'limits': ['Actions and their timing are not observed independently.',
                       'Occlusion alters multipath and can affect several microphones; rear microphone and speaker mapping are untested.',
                       'A larger complex-step signal during instructed motion is an association, not a hand detector or coordinate validation.',
                       'This report never verifies geometry or enables 2D automatically.']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('session', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    try:
        report = analyse(args.session)
    except (OSError, ValueError, KeyError) as e:
        parser.exit(2, f'Cannot analyse guided session: {e}\n')
    text = json.dumps(report, indent=2, allow_nan=False)
    if args.output:
        args.output.write_text(text + '\n')
    print(text)


if __name__ == '__main__':
    main()
