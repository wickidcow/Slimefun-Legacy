"""Synthetic refusal and consistency controls; no server execution."""
import copy
import unittest

try:
    from . import verify_v84_normal_play as gate
except ImportError:
    import verify_v84_normal_play as gate

C, B, W, H, E = ('a' * 64, 'b' * 64, 'c' * 64, 'd' * 64, 'e' * 64)


def fixture():
    zero = dict.fromkeys(gate.COUNTERS, 0)
    common = {'workload_sha256': W, 'connected_non_op': True, 'raw_evidence_sha256': E,
              'steady_tick_ns': list(range(1, 101)), 'cold_tick_ns': [900], 'output_sha256': H}
    base = dict(common, core_sha256=B)
    normal = dict(common, core_sha256=C, raw_evidence_sha256='f' * 64, steady_tick_ns=list(range(2, 102)),
                  counters_before=dict(zero), counters_after=dict(zero),
                  repair_files_before_sha256=H, repair_files_after_sha256=H,
                  historical_stack_sha256=dict.fromkeys(gate.PATHS, H),
                  new_item={'item_id': 'TEST_ITEM', 'expected_model': 12, 'observed_model': 12, 'crafted_non_op': True,
                            'rendered_correctly': True, 'served_pack_sha256': H, 'client_evidence_sha256': '2' * 64})
    for checkpoint in ('after_restart', 'after_workload'):
        normal[checkpoint] = {'live_repair': False, 'operation_pending': False}
    return {'schema': 'v84-normal-play-2', 'isolated_clone': True, 'workload_sha256': W,
            'lanes': {'baseline': base, 'candidate': normal},
            'positive_control': {'separate_isolated_clone': True, 'operator_prompt_confirmed': True,
                                 'core_sha256': C, 'raw_evidence_sha256': '1' * 64,
                                 'counters_before': dict(zero), 'counters_after': dict.fromkeys(gate.COUNTERS, 1),
                                 'historical_before_sha256': H, 'historical_after_sha256': E,
                                 'numeric_only_conservation_verified': True}}


class NormalPlayTest(unittest.TestCase):
    def test_consistent_receipt(self):
        result = gate.verify(fixture(), C, B, W, H, 'TEST_ITEM', 12)
        self.assertEqual(result['steady_p95_delta_ns'], 1)
        self.assertEqual(result['timings']['baseline']['steady_p95_ns'], 95)
        self.assertEqual(result['timings']['candidate']['cold_p95_ns'], 900)

    def test_refusals(self):
        changes = [
            (('schema',), 'v84-normal-play-1'),
            (('isolated_clone',), False),
            (('lanes', 'candidate', 'core_sha256'), B),
            (('lanes', 'candidate', 'workload_sha256'), B),
            (('lanes', 'candidate', 'connected_non_op'), False),
            (('lanes', 'candidate', 'steady_tick_ns'), [1]),
            (('lanes', 'candidate', 'cold_tick_ns'), []),
            (('lanes', 'candidate', 'after_restart', 'live_repair'), True),
            (('lanes', 'candidate', 'after_workload', 'operation_pending'), True),
            (('lanes', 'candidate', 'counters_after'), {}),
            (('lanes', 'candidate', 'counters_after', 'repair_jobs'), 1),
            (('lanes', 'candidate', 'counters_before', 'repair_jobs'), 1),
            (('lanes', 'candidate', 'counters_after', 'repair_jobs'), False),
            (('lanes', 'candidate', 'repair_files_after_sha256'), E),
            (('lanes', 'candidate', 'historical_stack_sha256', 'cargo'), E),
            (('lanes', 'candidate', 'historical_stack_sha256'), {'before': H}),
            (('lanes', 'candidate', 'new_item', 'item_id'), 'WRONG_ITEM'),
            (('lanes', 'candidate', 'new_item', 'served_pack_sha256'), E),
            (('lanes', 'candidate', 'new_item', 'observed_model'), 13),
            (('lanes', 'candidate', 'new_item', 'rendered_correctly'), False),
            (('lanes', 'candidate', 'output_sha256'), E),
            (('positive_control', 'counters_after', 'repair_jobs'), 0),
            (('positive_control', 'historical_after_sha256'), H),
            (('positive_control', 'numeric_only_conservation_verified'), False),
        ]
        for path, value in changes:
            with self.subTest(path=path, value=value):
                receipt = copy.deepcopy(fixture())
                cursor = receipt
                for part in path[:-1]:
                    cursor = cursor[part]
                cursor[path[-1]] = value
                with self.assertRaises(ValueError):
                    gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)

    def test_self_consistent_wrong_model_refused(self):
        receipt = fixture()
        receipt['lanes']['candidate']['new_item'].update(expected_model=13, observed_model=13)
        with self.assertRaisesRegex(ValueError, 'independently pinned model'):
            gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)

    def test_bracketed_molten_item_id(self):
        receipt = fixture()
        item = receipt['lanes']['candidate']['new_item']
        item.update(item_id='MOLTEN_[DIAMOND_ORE]', expected_model=2204008, observed_model=2204008)
        gate.verify(receipt, C, B, W, H, 'MOLTEN_[DIAMOND_ORE]', 2204008)
        for bad in ('MOLTEN_[]', 'MOLTEN_[IRON', 'MOLTEN_[IRON] '):
            item['item_id'] = bad
            with self.subTest(item_id=bad), self.assertRaisesRegex(ValueError, 'Invalid pinned item ID'):
                gate.verify(receipt, C, B, W, H, bad, 2204008)

    def test_same_core_comparison_refused(self):
        receipt = fixture()
        receipt['lanes']['baseline']['core_sha256'] = C
        with self.assertRaisesRegex(ValueError, 'cores must differ'):
            gate.verify(receipt, C, C, W, H, 'TEST_ITEM', 12)

    def test_invalid_independent_pins_refused(self):
        for pins in [('wrong', 'TEST_ITEM', 12), (H, '', 12), (H, 'TEST_ITEM', 0),
                     (H, 'TEST_ITEM', True), (H, 'TEST_ITEM', 12.0)]:
            with self.subTest(pins=pins), self.assertRaises(ValueError):
                gate.verify(fixture(), C, B, W, *pins)

    def test_reused_evidence_refused(self):
        for lane, value in [('candidate', E), ('positive_control', E), ('positive_control', 'f' * 64)]:
            with self.subTest(lane=lane, value=value):
                receipt = fixture()
                row = receipt['positive_control'] if lane == 'positive_control' else receipt['lanes'][lane]
                row['raw_evidence_sha256'] = value
                with self.assertRaisesRegex(ValueError, 'Reused raw evidence'):
                    gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)

    def test_unrelated_control_stack_refused(self):
        receipt = fixture()
        receipt['positive_control']['historical_before_sha256'] = 'f' * 64
        with self.assertRaisesRegex(ValueError, 'different historical stack'):
            gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)

    def test_client_recording_belongs_to_candidate_lane(self):
        receipt = fixture()
        candidate = receipt['lanes']['candidate']
        item = candidate['new_item']
        item['client_evidence_sha256'] = candidate['raw_evidence_sha256']
        gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)
        for source in (receipt['lanes']['baseline'], receipt['positive_control']):
            item['client_evidence_sha256'] = source['raw_evidence_sha256']
            with self.assertRaisesRegex(ValueError, 'client evidence'):
                gate.verify(receipt, C, B, W, H, 'TEST_ITEM', 12)

    def test_duplicate_json_refusal(self):
        with self.assertRaises(ValueError):
            gate.unique_json('{"schema": 1, "schema": 2}')


if __name__ == '__main__':
    unittest.main()
