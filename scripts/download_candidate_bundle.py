#!/usr/bin/env python3
"""Download only the successful bundle for this exact head/event and tested source.

Never fall back to a release archive when a candidate build fails or is absent.
GitHub run head_sha identifies the PR head; core_source_commit identifies the
actual checkout tested by the build. Push builds use the same head/source; PR
builds retain their distinct merge source. Both identities and the event are required.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import stat
import subprocess
import time
import zipfile
from pathlib import Path

WORKFLOW = '.github/workflows/build-sfl-addons-compat-bundle.yml'
BUNDLE = 'SF_Addons_1.21.11-26.3.zip'


def query_runs(repository: str, head: str, event: str, deadline: float) -> dict:
    """Retry only temporary query failures within the existing overall deadline."""
    command = ['gh', 'api',
               f'repos/{repository}/actions/runs?event={event}&head_sha={head}&per_page=100']
    for attempt in range(1, 4):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError('Candidate workflow query deadline expired; no release fallback')
        try:
            result = subprocess.run(command, capture_output=True, text=True,
                                    check=True, timeout=min(45, remaining))
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as failure:
            detail = str(failure.stderr or '')
            temporary = isinstance(failure, subprocess.TimeoutExpired) or re.search(
                r'HTTP (?:429|5\d\d)\b|TLS handshake timeout|i/o timeout|'
                r'connection reset|connection timed out|temporary failure in name resolution|'
                r'unexpected EOF', detail, re.IGNORECASE)
            if not temporary or attempt == 3:
                raise RuntimeError(
                    f'Candidate workflow query failed after {attempt} attempt(s); '
                    f'no release fallback: {detail.strip() or type(failure).__name__}') from failure
            print(f'Temporary GitHub workflow query failure (attempt {attempt}/3); retrying', flush=True)
            time.sleep(min(5 * attempt, max(0, deadline - time.monotonic())))
        else:
            # A malformed successful response is not a transient transport failure.
            return json.loads(result.stdout)
    raise AssertionError('Unreachable retry state')


def select_run(payload: dict, head: str, event: str = 'pull_request') -> dict | None:
    if event not in {'pull_request', 'push'}:
        raise ValueError('Only pull_request and push bundle events are supported')
    matches = [row for row in payload['workflow_runs']
               if row.get('path') == WORKFLOW and row.get('head_sha') == head
               and row.get('event') == event]
    return max(matches, key=lambda row: row['id']) if matches else None


def valid_candidate_name(row: dict, matrix: dict) -> bool:
    name = row['jar']
    if not isinstance(name, str):
        return False
    # The canonical archive uses parentheses only for the WorldEdit support range.
    # Use the checkout's matrix, not a range supplied by the downloaded manifest.
    if row['repository'] == 'wickidcow/WorldEditSlimefun':
        versions = matrix.get('compatibility', {}).get('minecraft_versions', {})
        match = re.fullmatch(r'SF_SFWorldEdit([0-9]+(?:\.[0-9]+)+)_'
                             r'\(([0-9]+(?:\.[0-9]+)+)-([0-9]+(?:\.[0-9]+)+)\)\.jar', name)
        return match is not None and match.groups() == (
            row.get('version'), versions.get('minimum'), versions.get('primary'))
    return (not name.casefold().startswith('sf_sfworldedit')
            and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.+-]*\.jar', name) is not None
            and not re.fullmatch(r'CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]', name.split('.', 1)[0], re.I))


def verify_bundle(path: Path, matrix: dict, source: str) -> dict:
    expected = {row['repository']: row for row in matrix['addons']}
    if not expected or len(expected) != len(matrix['addons']):
        raise ValueError('Empty or duplicate expected addon matrix')
    for repository, row in expected.items():
        pinned = row.get('source_commit')
        if not isinstance(pinned, str) or not re.fullmatch(r'[0-9a-f]{40}', pinned):
            raise ValueError(f'Missing or invalid addon source pin for {repository}')
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)) or archive.testzip() is not None:
            raise ValueError('Duplicate entries or corrupt bundle')
        for member in archive.infolist():
            kind = stat.S_IFMT(member.external_attr >> 16)
            if (member.orig_filename != member.filename or member.is_dir()
                    or member.external_attr & 0x10 or kind not in (0, stat.S_IFREG)):
                raise ValueError(f'Non-regular or ambiguous candidate member: {member.filename!r}')
        manifest = json.loads(archive.read('SF_ADDON_MANIFEST.json'))
        if manifest.get('core_source_commit') != source:
            raise ValueError('Candidate bundle was built from a different core checkout')
        rows = manifest['addons']
        if len(rows) != len(expected) or {row['repository'] for row in rows} != set(expected):
            raise ValueError('Candidate bundle does not contain the exact maintained addon set')
        jars = set()
        portable_names = set()
        for row in rows:
            name = row['jar']
            if not valid_candidate_name(row, matrix) or name.casefold() in portable_names:
                raise ValueError('Invalid or duplicate plugin JAR name')
            jars.add(name)
            portable_names.add(name.casefold())
            pinned = expected[row['repository']]['source_commit']
            if row['commit'] != pinned:
                raise ValueError(f"Wrong addon source for {row['repository']}")
            if hashlib.sha256(archive.read(name)).hexdigest() != row['sha256']:
                raise ValueError(f'Addon checksum mismatch: {name}')
        if {name for name in names if name.lower().endswith('.jar')} != jars:
            raise ValueError('Unlisted plugin JAR in candidate bundle')
        # The producer emits a flat archive: pinned JARs and these metadata files only.
        # Do not accept path aliases, arbitrary files, or Windows-normalized collisions.
        if set(names) - jars - {'SF_ADDON_MANIFEST.json', 'COMPATIBILITY.txt', 'SHA256SUMS.txt'}:
            raise ValueError('Unexpected candidate bundle member')
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repository', required=True)
    parser.add_argument('--head', required=True)
    parser.add_argument('--source', required=True)
    parser.add_argument('--event', choices=['pull_request', 'push'], default='pull_request')
    parser.add_argument('--matrix', type=Path, default=Path('compatibility/sfl-addon-release-matrix.json'))
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--timeout', type=int, default=1800)
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', args.repository):
        parser.error('Invalid repository name')
    if not all(re.fullmatch(r'[0-9a-f]{40}', value) for value in (args.head, args.source)):
        parser.error('Expected full commit hashes')
    if not 1 <= args.timeout <= 4800:
        parser.error('Timeout must be between 1 and 4800 seconds')
    args.output.mkdir(parents=True, exist_ok=True)
    target = args.output / BUNDLE
    if target.exists():
        raise RuntimeError('Refusing to reuse an existing candidate bundle')
    deadline = time.monotonic() + args.timeout
    while time.monotonic() < deadline:
        run = select_run(query_runs(args.repository, args.head, args.event, deadline), args.head, args.event)
        if run and run['status'] == 'completed':
            if run['conclusion'] != 'success':
                raise RuntimeError(f"Candidate bundle run {run['id']} finished with {run['conclusion']}; no release fallback")
            subprocess.run(['gh', 'run', 'download', str(run['id']), '--repo', args.repository,
                            '--name', 'SF_Addons_1.21.11-26.3', '--dir', str(args.output)],
                           check=True, timeout=180)
            manifest = verify_bundle(target, json.loads(args.matrix.read_text()), args.source)
            digest = hashlib.sha256(target.read_bytes()).hexdigest()
            source_kind = 'matching-pr-artifact' if args.event == 'pull_request' else 'matching-push-artifact'
            (args.output / 'bundle-source.txt').write_text(
                f"source={source_kind}\nrun_id={run['id']}\nhead_sha={args.head}\n"
                f'core_source_commit={args.source}\nsha256={digest}\n')
            print(f"Verified {len(manifest['addons'])} addons from exact candidate run {run['id']}", flush=True)
            return 0
        print(f"Waiting for candidate bundle head {args.head[:8]}: "
              f"{run['status'] if run else 'not yet scheduled'}", flush=True)
        time.sleep(min(15, max(0, deadline - time.monotonic())))
    raise RuntimeError('The exact candidate bundle did not complete before the timeout; no release fallback')


if __name__ == '__main__':
    raise SystemExit(main())
