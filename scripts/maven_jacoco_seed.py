"""Proof that the pinned JaCoCo agent and report ran on a fresh fixture."""
from pathlib import Path
import xml.etree.ElementTree as ET


def verify_jacoco_run(work: Path):
    execution = work / "target/jacoco.exec"
    report = work / "target/site/jacoco/jacoco.xml"
    if not execution.is_file() or execution.stat().st_size <= 5:
        raise RuntimeError("Missing JaCoCo execution data")
    if not report.is_file():
        raise RuntimeError("Missing JaCoCo XML report")
    root = ET.parse(report).getroot()
    classes = root.findall("./package/class[@name='Bootstrap']")
    if root.tag != "report" or len(classes) != 1:
        raise RuntimeError("Expected exactly one JaCoCo fixture class")
    methods = classes[0].findall("./method[@name='value'][@desc='()I']")
    if len(methods) != 1:
        raise RuntimeError("Missing JaCoCo fixture method")
    counters = methods[0].findall("./counter[@type='INSTRUCTION']")
    if len(counters) != 1 or counters[0].get("missed") != "0":
        raise RuntimeError("JaCoCo fixture method was not fully covered")
    covered = counters[0].get("covered", "")
    if not covered.isascii() or not covered.isdecimal() or int(covered) <= 0:
        raise RuntimeError("JaCoCo fixture method has no covered instructions")
