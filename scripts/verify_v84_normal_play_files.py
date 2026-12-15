"""Verify local private normal-play evidence bytes, not their semantic claims."""
import hashlib
import re
import stat


def verify_files(directory, receipt, candidate, baseline, workload, served_pack):
    """Check fixed filenames against independent pins and receipt digests.

    Run on a stopped, isolated evidence copy. No files are uploaded or changed.
    Matching bytes do not establish the truth of a runtime observation.
    """
    lanes = receipt['lanes']
    expected = {
        'baseline.jar': baseline,
        'candidate.jar': candidate,
        'workload': workload,
        'served-pack.zip': served_pack,
        'baseline-evidence': lanes['baseline']['raw_evidence_sha256'],
        'candidate-evidence': lanes['candidate']['raw_evidence_sha256'],
        'positive-control-evidence': receipt['positive_control']['raw_evidence_sha256'],
        'client-evidence': lanes['candidate']['new_item']['client_evidence_sha256'],
    }
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError('Evidence directory must be a real directory')
    verified = {}
    for name, pin in expected.items():
        if not isinstance(pin, str) or not re.fullmatch('[0-9a-f]{64}', pin):
            raise ValueError('Invalid evidence pin: ' + name)
        path = directory / name
        if path.is_symlink():
            raise ValueError('Symbolic link refused: ' + name)
        before = path.stat()
        if not stat.S_ISREG(before.st_mode) or before.st_size == 0:
            raise ValueError('Evidence must be a nonempty regular file: ' + name)
        digest = hashlib.sha256()
        with path.open('rb') as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b''):
                digest.update(chunk)
        after = path.stat()
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) != (
                after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns):
            raise ValueError('Evidence changed while hashing: ' + name)
        if digest.hexdigest() != pin:
            raise ValueError('Evidence SHA-256 mismatch: ' + name)
        verified[name] = {'sha256': pin, 'bytes': before.st_size}
    return verified
