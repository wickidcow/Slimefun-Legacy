"""Measure numeric mapping coverage, not item rendering or carrier parity."""


def measure(models, pairs, atlas_count):
    numbers = {number for _, number in pairs}
    represented = sorted(name for name, number in models.items() if number in numbers)
    missing = sorted(set(models) - set(represented))
    return {
        'assigned_slimefun_ids': len(models),
        'assigned_slimefun_ids_with_mapped_number': len(represented),
        'total_slimefun_mappings': len(pairs),
        'atlas_entries': atlas_count,
        'unrepresented_slimefun_ids': missing,
    }


def problems(provenance, coverage):
    counts = provenance.get('counts')
    if not isinstance(counts, dict):
        return ['Geyser provenance coverage counts missing']
    issues = []
    for field in ('assigned_slimefun_ids', 'assigned_slimefun_ids_with_mapped_number',
                  'total_slimefun_mappings', 'atlas_entries'):
        if type(counts.get(field)) is not int or counts[field] != coverage[field]:
            issues.append('Geyser provenance coverage differs: ' + field)
    return issues
