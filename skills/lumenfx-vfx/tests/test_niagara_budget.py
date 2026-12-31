"""Keep Niagara simulation costs separate from per-renderer pixel and light costs."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from validate_lumenfx_effect import validate_effect


def renderer(name, maximum=6, kind="sprite", **extra):
    return dict(name=name, renderer=kind, material="test", integrator="niagara",
                width=1, height=1, max_particles=maximum, **extra)


def emitter(name, *renderers, maximum=6, **extra):
    return dict(name=name, renderers=[{"name": item} for item in renderers],
                max_particles=maximum, **extra)


def inspect(simulations, draws, **options):
    data = dict(format_version=1, materials={"test": {"blend": "alpha"}},
                emitters=draws, niagara={"emitters": simulations})
    return validate_effect(data, "probe.json", **options)


class NiagaraBudgetTests(unittest.TestCase):
    def test_event_producer_crosses_boundary_without_extra_draw(self):
        simulations = [emitter(f"source{i}", f"sprite{i}") for i in range(8)]
        draws = [renderer(f"sprite{i}") for i in range(8)]
        findings, summary = inspect(simulations + [emitter("events", maximum=32)], draws)
        self.assertEqual([finding.code for finding in findings], ["EMITTER_COUNT_HIGH"])
        self.assertEqual(summary["emitters"], 9)
        self.assertEqual(summary["renderers"], 8)
        self.assertEqual(summary["total_max_particles"], 80)
        self.assertEqual(summary["overdraw_score"], 48)

    def test_disabled_slot_does_not_simulate(self):
        disabled = emitter("inactive", maximum=1_000_000, disabled={"stateless": False, "has_emitter": True})
        findings, summary = inspect([emitter("live", "single"), disabled], [renderer("single")],
                                    require_niagara_peaks=True)
        self.assertEqual(findings, [])
        self.assertEqual(summary["emitters"], 1)
        self.assertEqual(summary["total_max_particles"], 6)
        self.assertEqual(summary["niagara_overflow_ceiling_emitters"], 0)

    def test_multiple_renderers_share_one_simulation(self):
        draws = [renderer("first"), renderer("second"), renderer("glow", kind="light")]
        simulation = emitter("data", "first", "second", "glow")
        findings, summary = inspect([simulation], draws, niagara_peaks={"probe": {"DATA": 5}})
        self.assertEqual(findings, [])
        self.assertEqual(summary["emitters"], 1)
        self.assertEqual(summary["renderers"], 3)
        self.assertEqual(summary["total_max_particles"], 5)
        self.assertEqual(summary["niagara_measured_emitters"], 1)
        self.assertEqual(summary["dynamic_lights"], 1)
        self.assertEqual(summary["overdraw_score"], 10)

    def test_rendererless_peak_is_required_and_can_be_measured(self):
        simulations = [emitter("child", "sprite"), emitter("source", maximum=1_000_000)]
        draws = [renderer("sprite")]
        findings, summary = inspect(simulations, draws, require_niagara_peaks=True)
        self.assertEqual([f.code for f in findings], ["NIAGARA_PEAK_UNMEASURED"])
        self.assertEqual(findings[0].location, "niagara.emitters[source].max_particles")
        self.assertEqual(summary["total_max_particles"], 6)
        self.assertEqual(summary["niagara_overflow_ceiling_emitters"], 1)
        findings, summary = inspect(simulations, draws, require_niagara_peaks=True,
                                    niagara_peaks={"probe.json": {"source": 13}})
        self.assertEqual(findings, [])
        self.assertEqual(summary["total_max_particles"], 19)
        self.assertEqual(summary["niagara_measured_emitters"], 1)
        self.assertEqual(summary["overdraw_score"], 6)

    def test_rendererless_cpu_and_gpu_allocations_are_counted(self):
        cpu = emitter("cpu", maximum=1_000_000, fixed_particle_count=17)
        gpu = emitter("gpu", maximum=1_000_000, gpu_program={
            "emitter_settings": {"AllocationMode": "ManualEstimate", "PreAllocationCount": 34}
        })
        findings, summary = inspect([cpu, gpu, emitter("logic", "visible")], [renderer("visible")],
                                    require_niagara_peaks=True)
        self.assertEqual(findings, [])
        self.assertEqual(summary["total_max_particles"], 57)
        self.assertEqual(summary["overdraw_score"], 6)

    def test_explicit_source_and_legacy_inline_renderer_do_not_double_count(self):
        simulations = [{"name": "inline"}, emitter("link")]
        draws = [renderer("inline"), renderer("surface", source_emitter="Link")]
        findings, summary = inspect(simulations, draws)
        self.assertEqual(findings, [])
        self.assertEqual(summary["emitters"], 2)
        self.assertEqual(summary["total_max_particles"], 12)

    def test_rendererless_invalid_limit_is_detected(self):
        for invalid in (-3, True, "six"):
            with self.subTest(limit=invalid):
                findings, summary = inspect([emitter("bad", maximum=invalid), emitter("ok", "sprite")],
                                            [renderer("sprite")])
                self.assertEqual([f.code for f in findings], ["INVALID_MAX_PARTICLES"])
                self.assertEqual(summary["error_count"], 1)

    def test_non_niagara_budget_unchanged(self):
        draws = [renderer("a"), renderer("b")]
        for draw in draws:
            del draw["integrator"]
        findings, summary = validate_effect({"format_version": 1, "materials": {"test": {}},
                                              "emitters": draws}, "plain.json")
        self.assertEqual(findings, [])
        self.assertEqual(summary["emitters"], 2)
        self.assertEqual(summary["total_max_particles"], 12)
        self.assertEqual(summary["overdraw_score"], 12)


if __name__ == "__main__":
    unittest.main()
