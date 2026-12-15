#!/usr/bin/env python3
"""Reject configuration-load failures in a completed, normalized server log.

This is a supplementary smoke gate, not a substitute for plugin-enable,
clean-shutdown, inventory-preservation, or gameplay checks.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

FAILURES = (
    re.compile(r"\bInvalidConfigurationException\b"),
    re.compile(r"\bsnakeyaml\.(?:parser\.ParserException|scanner\.ScannerException|constructor\.ConstructorException|error\.YAMLException)\b"),
    re.compile(r"\b(?:cannot|could not|unable to|failed to)\s+(?:load|parse|read)\b[^\r\n]*\.ya?ml\b", re.IGNORECASE),
    re.compile(r"\berror\s+(?:loading|parsing|reading)\b[^\r\n]*\.ya?ml\b", re.IGNORECASE),
)

# Inspect the entire completed boot. Paper may report a POI violation after
# acknowledging stop but before logging "Stopping server", even with exit 0.
STACK_FAILURE = re.compile(
    r"\[[^\n\]]*(?:ERROR|FATAL)\]|Watchdog|Accessing poi chunk off-main|"
    r"Thread failed (?:main thread|region) check|Error occurred while (?:enabling|disabling)|"
    r"NoClassDefFoundError|NoSuchMethodError|AbstractMethodError|IncompatibleClassChangeError", re.I)


def configuration_failures(text: str) -> list[tuple[int, str]]:
    """Return each failed line once, in its original order, without changing it."""
    return [
        (number, line)
        for number, line in enumerate(text.splitlines(), start=1)
        if any(pattern.search(line) for pattern in FAILURES)
    ]


def full_stack_failures(text: str) -> list[tuple[int, str]]:
    failures = dict(configuration_failures(text))
    failures.update((i, line) for i, line in enumerate(text.splitlines(), 1) if STACK_FAILURE.search(line))
    return sorted(failures.items())


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="Completed normalized server console log")
    parser.add_argument("--full-stack", action="store_true", help="Require one complete, error-free server cycle")
    args = parser.parse_args(argv)
    try:
        text = args.log.read_text(encoding="utf-8")
    except (OSError, UnicodeError) as exc:
        print(f"Runtime configuration validation failed: cannot read {args.log}: {exc}", file=sys.stderr)
        return 1
    if not text.strip():
        print(f"Runtime configuration validation failed: empty log {args.log}", file=sys.stderr)
        return 1
    failures = full_stack_failures(text) if args.full_stack else configuration_failures(text)
    if failures:
        label = "Full-stack log" if args.full_stack else "Runtime configuration"
        print(f"{label} validation failed: {len(failures)} matching lines in {args.log}", file=sys.stderr)
        for number, line in failures[:40]:
            print(f"{number}: {line}", file=sys.stderr)
        if len(failures) > 40:
            print("Further matches omitted; inspect the retained complete log.", file=sys.stderr)
        return 1
    if args.full_stack:
        sequence = re.findall(r"^\[\d\d:\d\d:\d\d INFO\]: (Done \([^\n]*|Stopping server)$", text, re.M)
        if len(sequence) != 2 or not sequence[0].startswith("Done (") or sequence[1] != "Stopping server":
            print(f"Missing, repeated or out-of-order startup and shutdown in {args.log}", file=sys.stderr)
            return 1
    print(f"Runtime configuration validation passed: {args.log}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
