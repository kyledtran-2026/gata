import contextlib
import io
import unittest
from pathlib import Path

from gata_in import registry
from gata_in.config import ConfigFile, Overrides, resolve
from gata_in.main import build_parser
from gata_in.menu import Menu, _numbers, quote
from gata_in.registry import Context, find
from tests.fake_gata import FakeGata

RUN_A = "01a28250-7a95-7b6d-b1af-d3f46c112f36"
RUN_B = "01a28250-7a95-7b6d-b1af-d3f46c112f37"


class Script:
    """input() replacement: answers in order; an exception instance is raised instead."""

    def __init__(self, *answers):
        self.answers = list(answers)
        self.prompts = []

    def __call__(self, prompt):
        self.prompts.append(prompt)
        if not self.answers:
            raise EOFError
        answer = self.answers.pop(0)
        if isinstance(answer, BaseException):
            raise answer
        return answer


def menu(base_url, *answers, global_args=(), ran=None):
    ctx = Context(resolve(Overrides(base_url=base_url, api_key="k"), ConfigFile(Path("x.toml"), exists=False), {}))
    script = Script(*answers)

    def record(cmd, c, ns):
        ran.append((cmd, ns))
        return 0

    m = Menu(build_parser(), ctx, "gata-in", global_args, input_fn=script,
             run_command=record if ran is not None else None)
    return m, script


def quietly(fn, *args):
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        result = fn(*args)
    return result, out.getvalue()


class CollectTest(unittest.TestCase):
    """Answers to the prompts become the argv the command line would have."""

    def setUp(self):
        self.gata = FakeGata().__enter__()

    def tearDown(self):
        self.gata.__exit__(None, None, None)

    def test_refresh_with_typed_ids_choice_and_defaults(self):
        self.gata.route("GET", "/api/v1/pipeline/runs?latest=true&limit=30", [])
        # picker lists nothing -> typed ids; bad id re-asked; step; mode 2 = STALE; wait yes; defaults kept
        m, _ = menu(self.gata.url, RUN_A, "nope", RUN_B, "", "320", "2", "y", "", "")
        argv, _ = quietly(m.collect, find("runs", "refresh"))
        self.assertEqual([RUN_A, RUN_B, "--from-step", "320", "--mode", "STALE", "--wait"], argv)

    def test_retrigger_picks_failed_runs_by_number(self):
        self.gata.route("GET", "/api/v1/pipeline/runs?state=FAILED&latest=true&limit=30", [
            {"runId": RUN_A, "state": "FAILED", "step": 600, "stepCode": "q", "document": "a.pdf"},
            {"runId": RUN_B, "state": "FAILED", "step": 320, "stepCode": "t", "document": "b.pdf"}])
        m, _ = menu(self.gata.url, "1-2", "n", "", "")
        argv, out = quietly(m.collect, find("runs", "retrigger"))
        self.assertEqual([RUN_A, RUN_B], argv)
        self.assertIn("a.pdf", out)

    def test_project_picker_gives_the_name_form(self):
        self.gata.route("GET", "/api/v1/customers", [{"id": "c1", "name": "Peterbilt Trucks"}])
        self.gata.route("GET", "/api/v1/customers/c1/projects",
                        [{"id": "p0", "name": "Parts Catalogs"}, {"id": "p1", "name": "Service Manuals"}])
        m, _ = menu(self.gata.url, "2", "600", "y", "", "")
        argv, _ = quietly(m.collect, find("pipeline", "fill-gaps"))
        self.assertEqual(["--project", "Peterbilt Trucks/Service Manuals", "--step", "600", "--wait"], argv)

    def test_optional_project_can_be_left_out(self):
        m, _ = menu(self.gata.url, "n", "", "y")
        argv, _ = quietly(m.collect, find("pipeline", "watch"))
        self.assertEqual(["--once"], argv)

    def test_server_down_falls_back_to_typing(self):
        m, _ = menu("http://127.0.0.1:9", "Peterbilt Trucks/Service Manuals", "600", "", "", "")
        argv, out = quietly(m.collect, find("pipeline", "fill-gaps"))
        self.assertEqual(["--project", "Peterbilt Trucks/Service Manuals", "--step", "600"], argv)
        self.assertIn("type it instead", out)

    def test_many_values_one_per_line(self):
        m, _ = menu(self.gata.url, "", "Peterbilt Trucks", "", "Service Manuals", "", "a.pdf", '"D:/my manuals"', "",
                    "", "n", "n", "y")
        argv, _ = quietly(m.collect, find("documents", "upload"))
        self.assertEqual(["--customer", "Peterbilt Trucks", "--project", "Service Manuals",
                          "--files", "a.pdf", "D:/my manuals", "--dry-run"], argv)


class FlowTest(unittest.TestCase):

    def test_pick_area_and_action_print_the_command_and_run_it(self):
        ran = []
        m, _ = menu("http://127.0.0.1:9", "keys", "1", "", "q", "q", ran=ran, global_args=["--profile", "local"])
        code, out = quietly(m.run)
        self.assertEqual(0, code)
        self.assertEqual("new-api-key", ran[0][0].name)
        self.assertIn("$ gata-in --profile local keys new-api-key", out)
        self.assertEqual("local", ran[0][1].profile)

    def test_ctrl_c_in_a_prompt_cancels_and_returns_to_the_actions(self):
        ran = []
        m, script = menu("http://127.0.0.1:9", "runs", "status", KeyboardInterrupt(), "q", "q", ran=ran)
        _, out = quietly(m.run)
        self.assertEqual([], ran)
        self.assertIn("cancelled", out)
        self.assertEqual("runs: action> ", script.prompts[-2])

    def test_end_of_input_at_the_top_leaves(self):
        m, _ = menu("http://127.0.0.1:9")
        self.assertEqual(0, quietly(m.run)[0])

    def test_start_in_an_area(self):
        m, script = menu("http://127.0.0.1:9", "q", "q")
        quietly(m.run, "pipeline")
        self.assertEqual("pipeline: action> ", script.prompts[0])

    def test_real_run_reports_the_exit_code(self):
        with FakeGata() as gata:
            gata.route("POST", f"/api/v1/runs/{RUN_A}/retrigger",
                       (409, {"status": 409, "title": "Conflict", "detail": "not FAILED"}))
            gata.route("GET", "/api/v1/pipeline/runs?state=FAILED&latest=true&limit=30", [])
            m, _ = menu(gata.url, "runs", "retrigger", RUN_A, "", "n", "", "", "", "q", "q")
            _, out = quietly(m.run)
        self.assertIn("409 Conflict: not FAILED", out)
        self.assertIn("(exit 1)", out)


class RegistryTest(unittest.TestCase):

    def test_a_registered_command_shows_up_without_menu_code(self):
        @registry.command("config", "zz-test", "test command", registry.Arg("count", "how many", type=int),
                          needs_server=False)
        def zz(ctx, args):
            return 0
        try:
            ran = []
            m, _ = menu("http://127.0.0.1:9", "config", "zz-test", "3", "", "q", "q", ran=ran)
            _, out = quietly(m.run)
            self.assertIn("zz-test", out)
            self.assertEqual(3, ran[0][1].count)
        finally:
            registry._COMMANDS[:] = [c for c in registry._COMMANDS if c.name != "zz-test"]

    def test_every_command_has_a_prompt_for_every_argument(self):
        for area in registry.areas():
            for cmd in registry.commands_in(area.name):
                for arg in cmd.args:
                    self.assertTrue(arg.help, f"{cmd.area} {cmd.name} --{arg.name} needs help text for its prompt")


class HelpersTest(unittest.TestCase):

    def test_quote(self):
        self.assertEqual("0193-ab", quote("0193-ab"))
        self.assertEqual("D:\\manuals\\a.pdf", quote("D:\\manuals\\a.pdf"))
        self.assertEqual('"Peterbilt Trucks/Service Manuals"', quote("Peterbilt Trucks/Service Manuals"))
        self.assertEqual('"*.pdf"', quote("*.pdf"))
        self.assertEqual('""', quote(""))

    def test_numbers(self):
        self.assertEqual([1, 3], _numbers("1,3", 5))
        self.assertEqual([2, 3, 4], _numbers("2-4", 5))
        self.assertEqual([], _numbers("0", 5))
        self.assertEqual([], _numbers("6", 5))
        self.assertEqual([], _numbers("a", 5))


if __name__ == "__main__":
    unittest.main()
