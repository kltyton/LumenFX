"""Ensure the CLI and assembly reports use the same lamp budget."""
from unittest import TestCase

from .compose import Project, load_checks


def lamp(name, start=0, lifetime=1, **options):
    item = dict(name=name, renderer="simulation", max_particles=1, duration=1, lifetime=lifetime,
                rate=0, loop=False, bursts=[dict(time=start, count=1)],
                unity_renderer=dict(lights=dict(maximum=1, profile=dict(type="point"))))
    item.update(options)
    return item


class LightBudget(TestCase):
    def report(self, *emitters):
        project = Project(tier="combat")
        data = dict(format_version=2, materials={}, emitters=emitters)
        project.add_effect("demo:lamp", data)
        info = project.inspect()["effects"]["demo:lamp"]
        findings, summary = load_checks().validate_effect(dict(data, emitters=list(emitters)), "demo:lamp")
        self.assertEqual(info["summary"], summary)
        self.assertFalse([f for f in findings if f.severity == "ERROR"], findings)
        return summary["dynamic_lights"], "DYNAMIC_LIGHTS_HIGH" in {f.code for f in findings}

    def test_static_and_intermittent_track(self):
        self.assertEqual(self.report(lamp("fixed"), lamp("a", .25, .25), lamp("b", .75, .25)), (2, True))

    def test_adjacent_sampled_lights(self):
        samples = [lamp(f"sample{i}", i/6, 1/6, loop=True) for i in range(6)]
        self.assertEqual(self.report(*samples), (1, False))
        self.assertEqual(self.report(*samples, lamp("other", .5, .2, loop=True, duration=2)), (2, True))

    def test_non_profile_and_inactive_lights(self):
        params = [dict(maximum=9), {}, dict(maximum=8, ratio=0), dict(maximum=1, intensity=0)]
        emitters = [lamp(f"bag{i}", max_particles=3, unity_renderer=dict(lights=p))
                    for i, p in enumerate(params)]
        self.assertEqual(self.report(*emitters), (3, True))

    def test_complex_birth_schedule_and_plain_renderer(self):
        self.assertEqual(self.report(lamp("a", 0, .5, rate=1), lamp("b", .5, .5),
                                     lamp("c", renderer="light", unity_renderer={})), (3, True))

    def test_small_positive_window_keeps_a_slot(self):
        self.assertEqual(self.report(lamp("brief", .25, 1e-14)), (1, False))
