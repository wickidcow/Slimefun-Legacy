#!/usr/bin/env python3
"""Run the Maven command, retrying only transient resolution failures."""
import argparse
import os
from pathlib import Path

from compile_addon_paper_26_3 import stream_maven_command


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", type=Path, required=True)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command
    if command and command[0] == "--":
        command = command[1:]
    if not command or command[0] != "mvn":
        parser.error("Expected a Maven command")
    args.log.parent.mkdir(parents=True, exist_ok=True)
    with args.log.open("x", encoding="utf-8") as log:
        return stream_maven_command(command, cwd=Path.cwd(), env=dict(os.environ), log=log, max_attempts=3)


if __name__ == "__main__":
    raise SystemExit(main())
