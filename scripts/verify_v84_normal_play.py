"""Read-only evidence check for the v84 upgrade-only normal-play clone test.

Input is a normalized observation receipt, not a trusted runtime attestation.
SHA-256 fields identify retained raw evidence for independent inspection.
Use separate raw evidence for each workload lane and the positive control;
the positive control must start with the same serialized historical stack.
Candidate client evidence may be part of the candidate recording. It must
be distinct from the baseline and positive-control recordings.
The served pack and crafted item/model pins must come from independent review,
not from the receipt being checked.
Use --evidence-dir on a stopped private copy to verify actual retained bytes.
This does not launch a server, instrument it, or authorize a release.
"""
import argparse
import json
import re
from pathlib import Path

try:
    from .verify_v84_normal_play_files import verify_files
except ImportError:
    from verify_v84_normal_play_files import verify_files

COUNTERS = ('repair_visits', 'repair_jobs', 'repair_queue_entries', 'backup_writes', 'journal_writes')
PATHS = {'before', 'after_join', 'chest', 'backpack', 'hopper', 'cargo'}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(value):
    require(isinstance(value, str) and re.fullmatch('[0-9a-f]{64}', value), 'Invalid SHA-256')
    return value


def integer(value):
    require(type(value) is int and value >= 0, 'Expected nonnegative integer observation')
    return value


def unique_json(raw):
    def pairs(rows):
        result = {}
        for key, value in rows:
            require(key not in result, 'Duplicate JSON key: ' + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def p95(samples):
    require(isinstance(samples, list) and bool(samples), 'Missing tick samples')
    ordered = sorted(integer(value) for value in samples)
    return ordered[(95 * len(ordered) + 99) // 100 - 1]


def counters(before, after):
    require(set(before) == set(after) == set(COUNTERS), 'Missing repair instrumentation')
    result = {key: integer(after[key]) - integer(before[key]) for key in COUNTERS}
    require(all(value >= 0 for value in result.values()), 'Counter reset or wrap')
    return result


def verify(receipt, candidate, baseline, workload, served_pack, item_id, model):
    require(receipt['schema'] == 'v84-normal-play-2', 'Unexpected receipt schema')
    require(digest(candidate) != digest(baseline), 'Baseline and candidate cores must differ')
    digest(served_pack)
    require(isinstance(item_id, str) and re.fullmatch(r'(?:[A-Z0-9_]+|MOLTEN_\[[A-Z0-9_]+\])', item_id), 'Invalid pinned item ID')
    require(integer(model) > 0, 'Invalid pinned model')
    require(receipt['isolated_clone'] is True, 'Clone isolation not established')
    require(digest(receipt['workload_sha256']) == digest(workload), 'Workload mismatch')
    expected = {'baseline': baseline, 'candidate': candidate}
    lanes = receipt['lanes']
    require(set(lanes) == set(expected), 'Missing or unexpected workload lane')
    timings = {}
    for name, pin in expected.items():
        lane = lanes[name]
        require(digest(lane['core_sha256']) == digest(pin), 'Core mismatch: ' + name)
        require(digest(lane['workload_sha256']) == workload, 'Workload mismatch: ' + name)
        require(lane['connected_non_op'] is True, 'Missing non-op client: ' + name)
        digest(lane['raw_evidence_sha256'])
        require(len(lane['steady_tick_ns']) == len(lanes['baseline']['steady_tick_ns']),
                'Unequal steady-state sample counts')
        timings[name] = {'steady_p95_ns': p95(lane['steady_tick_ns']),
                         'cold_p95_ns': p95(lane['cold_tick_ns']),
                         'steady_count': len(lane['steady_tick_ns'])}
    normal = lanes['candidate']
    for checkpoint in ('after_restart', 'after_workload'):
        state = normal[checkpoint]
        require(state['live_repair'] is False and state['operation_pending'] is False,
                'Repair still enabled or pending: ' + checkpoint)
    delta = counters(normal['counters_before'], normal['counters_after'])
    require(not any(delta.values()), 'Unexpected repair activity during normal play')
    require(digest(normal['repair_files_before_sha256']) == digest(normal['repair_files_after_sha256']),
            'Backup or journal tree changed during normal play')
    historical = normal['historical_stack_sha256']
    require(set(historical) == PATHS, 'Incomplete historical item traversal')
    require(len({digest(value) for value in historical.values()}) == 1,
            'Historical stack changed during normal play')
    new = normal['new_item']
    require(new['item_id'] == item_id, 'New item differs from independently pinned item ID')
    require(integer(new['expected_model']) == model and integer(new['observed_model']) == model,
            'New item differs from independently pinned model')
    require(new['crafted_non_op'] is True and new['rendered_correctly'] is True,
            'Missing connected-client creation/render evidence')
    require(digest(new['served_pack_sha256']) == served_pack, 'Served pack differs from independent pin')
    client = digest(new['client_evidence_sha256'])
    require(digest(normal['output_sha256']) == digest(lanes['baseline']['output_sha256']),
            'Workload output differs from control')
    control = receipt['positive_control']
    require(control['separate_isolated_clone'] is True and control['operator_prompt_confirmed'] is True,
            'Missing isolated positive repair control')
    require(digest(control['core_sha256']) == candidate, 'Positive control core mismatch')
    evidence = {digest(lane['raw_evidence_sha256']) for lane in lanes.values()}
    evidence.add(digest(control['raw_evidence_sha256']))
    require(len(evidence) == 3, 'Reused raw evidence across workload or control lanes')
    require(client not in (lanes['baseline']['raw_evidence_sha256'], control['raw_evidence_sha256']),
            'Candidate client evidence reused from the baseline or positive control')
    require(digest(control['historical_before_sha256']) == historical['before'],
            'Positive control started with a different historical stack')
    positive = counters(control['counters_before'], control['counters_after'])
    require(all(value > 0 for value in positive.values()), 'Positive control did not exercise all counters')
    require(digest(control['historical_before_sha256']) != digest(control['historical_after_sha256']),
            'Positive control did not change historical stack')
    require(control['numeric_only_conservation_verified'] is True, 'Missing positive control conservation evidence')
    return {'timings': timings, 'steady_p95_delta_ns': timings['candidate']['steady_p95_ns'] -
            timings['baseline']['steady_p95_ns'], 'normal_repair_deltas': delta,
            'positive_repair_deltas': positive,
            'scope': 'Receipt consistency only; inspect raw evidence and assess timing budget independently.'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('receipt', type=Path)
    parser.add_argument('--candidate', required=True)
    parser.add_argument('--baseline', required=True)
    parser.add_argument('--workload', required=True)
    parser.add_argument('--served-pack', required=True, help='Independently verified served pack SHA-256')
    parser.add_argument('--item-id', required=True, help='Independently selected Slimefun item ID')
    parser.add_argument('--model', required=True, type=int, help='Effective canonical model for that item')
    parser.add_argument('--evidence-dir', type=Path,
                        help='Private directory with baseline.jar, candidate.jar, workload, served-pack.zip, '
                             'baseline-evidence, candidate-evidence, positive-control-evidence, client-evidence')
    args = parser.parse_args()
    receipt = unique_json(args.receipt.read_text())
    result = verify(receipt, args.candidate, args.baseline, args.workload,
                    args.served_pack, args.item_id, args.model)
    result['local_evidence_bytes_verified'] = args.evidence_dir is not None
    if args.evidence_dir is not None:
        result['local_evidence_files'] = verify_files(args.evidence_dir, receipt, args.candidate,
                                                     args.baseline, args.workload, args.served_pack)
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == '__main__':
    main()
