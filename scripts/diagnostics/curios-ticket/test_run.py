import unittest

from run import audit


BANNERS = {
    "paper-26.3-273": ("Paper", "26.3-273-main@f9a9898", "26.3.build.273-stable"),
    "paper-26.4-58": ("Paper", "26.4-58-main@7996df6", "26.4.build.58-alpha"),
    "purpur-26.4-2663": ("Purpur", "26.4-2663-HEAD@5b02f8e", "26.4.build.2663-experimental"),
}


def sample(runtime="paper-26.3-273"):
    software, revision, api = BANNERS[runtime]
    desc = revision + " (2026-12-10T01:43:52Z)"
    lines = [
        f"[bootstrap] Loading {software} {desc} for Minecraft {revision.split('-')[0]}",
        f"This server is running {software} version {desc} (Implementing API version {api})",
        "Starting Minecraft server on 127.0.0.1:0",
        "[Slimefun] Enabling Slimefun v4.1.83",
        "[Slimefun] Resonance Beacon chunk-loading policy: ALWAYS.",
        "Done (14.5s)!",
    ]

    def event(stage, values):
        n, s, b = values
        lines.append(f"[SharedTicketProbe] SHARED_TICKET {stage} native={n} stabilizer={s} beacon={b}")

    event("initial", "000")
    for order, remaining in (("stabilizer-first", "101"), ("beacon-first", "110")):
        for label, counts in zip(("reserve", "shared", "one-left", "held", "released"),
                                 ("110", "111", remaining, remaining, "000"), strict=True):
            event(order + "/" + label, counts)
    lines.append("Stopping server")
    event("shutdown", "000")
    lines.extend(("[Slimefun] Disabling Slimefun v4.1.83", "All RegionFile I/O tasks to complete"))
    return "".join("[12:00:00 INFO]: " + line + "\n" for line in lines)


class TicketTest(unittest.TestCase):
    def test_all_three_precise_runtime_contracts(self):
        for runtime in BANNERS:
            self.assertEqual(12, len(audit(sample(runtime), runtime, 0)))
            for other in BANNERS.keys() - {runtime}:
                with self.assertRaises(RuntimeError):
                    audit(sample(other), runtime, 0)

    def test_each_observation_must_be_unique_ordered_and_accurate(self):
        lines = sample().splitlines(keepends=True)
        for i, line in enumerate(lines):
            if "SHARED_TICKET" not in line:
                continue
            for replacement in ("", line * 2, line.replace("native=", "native=2"), line.replace("INFO", "WARN")):
                with self.subTest(i=i, change=replacement), self.assertRaises(RuntimeError):
                    audit(sample().replace(line, replacement), "paper-26.3-273", 0)
        lines[8], lines[9] = lines[9], lines[8]
        with self.assertRaises(RuntimeError):
            audit("".join(lines), "paper-26.3-273", 0)

    def test_no_late_poi_fault_watchdog_or_failed_stop(self):
        for problem in ("Accessing poi chunk off-main", "[12:00:00 ERROR]: shutdown", "Watchdog",
                        "Curios chunk ticket already absent", "SHARED_TICKET_FAIL", "Thread failed region check"):
            with self.subTest(problem=problem), self.assertRaises(RuntimeError):
                audit(sample() + problem, "paper-26.3-273", 0)
        with self.assertRaises(RuntimeError):
            audit(sample(), "paper-26.3-273", 137)

    def test_bind_bootstrap_source_channel_and_lifecycle_are_mandatory(self):
        for value in ("127.0.0.1:0", "main@f9a9898", "273-stable", "[bootstrap]", "policy: ALWAYS.",
                      "Stopping server", "Disabling Slimefun", "All RegionFile I/O tasks to complete"):
            with self.subTest(missing=value), self.assertRaises(RuntimeError):
                audit(sample().replace(value, "other"), "paper-26.3-273", 0)


if __name__ == "__main__":
    unittest.main()
