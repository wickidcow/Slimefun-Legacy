"""Select maintained compile targets from the exact release roster."""
import json
import os
from pathlib import Path
import re


def build_matrix(compatibility, release, pull_request):
    pins = {}
    for addon in release['addons']:
        repo = addon['repository']
        commit = addon.get('source_commit', '')
        if not re.fullmatch(r'wickidcow/(?:SF_[A-Za-z0-9_]+|WorldEditSlimefun)', repo):
            raise ValueError(f'Invalid maintained repository: {repo}')
        if repo in pins or not isinstance(commit, str) or not re.fullmatch(r'[0-9a-f]{40}', commit):
            raise ValueError(f'Duplicate repository or invalid source pin: {repo}')
        pins[repo] = commit
    source = ([row for row in compatibility['addons']
               if row.get('enabled', False) and row.get('tier') == 'required'
               and row.get('compile_enabled', True)] if pull_request else release['addons'])
    include = []
    seen = set()
    slugs = set()
    for addon in source:
        repo = addon['repository']
        slug = addon.get('slug') or repo.split('/', 1)[-1].lower()
        if repo not in pins or repo in seen:
            raise ValueError(f'Missing canonical pin or duplicate target: {repo}')
        if not re.fullmatch(r'[A-Za-z0-9_-]+', slug) or slug.casefold() in slugs:
            raise ValueError(f'Invalid or duplicate target slug: {slug}')
        seen.add(repo)
        slugs.add(slug.casefold())
        include.append({'repository': repo, 'slug': slug,
                        'tier': addon['tier'] if pull_request else 'maintained-release',
                        'source_commit': pins[repo]})
    if not include:
        raise ValueError('No maintained compile targets selected')
    return sorted(include, key=lambda row: row['repository'].lower())


def main():
    root = Path(__file__).resolve().parents[1] / 'compatibility'
    compatibility = json.loads((root / 'addon-compatibility-matrix.json').read_text(encoding='utf-8'))
    release = json.loads((root / 'sfl-addon-release-matrix.json').read_text(encoding='utf-8'))
    pr = os.environ['EVENT_NAME'] == 'pull_request'
    include = build_matrix(compatibility, release, pr)
    matrix = json.dumps({'include': include}, separators=(',', ':'))
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as output:
        output.write(f'matrix={matrix}\n')
        output.write(f'count={len(include)}\n')
        output.write(f'mode={"required-smoke" if pr else "full-maintained-matrix"}\n')


if __name__ == '__main__':
    main()
