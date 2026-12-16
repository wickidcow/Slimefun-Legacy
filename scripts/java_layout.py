"""Line wrapping support for Java source checks."""

import re


def unwrap_java(source: str) -> str:
    """Join wrapped calls while preserving spaces between distinct Java tokens."""
    source = re.sub(r"(?<=\()[ \t]*\r?\n\s*|[ \t]*\r?\n\s*(?=\.)", "", source)
    return re.sub(r"[ \t]*\r?\n\s*", " ", source)
