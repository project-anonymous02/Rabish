import os
import tempfile
import unittest
from pathlib import Path

from rabish import asset_path, download
from rabish_runtime import run_file


class RabishPythonRuntimeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.assets = self.root / "assets"
        self.assets.mkdir()

    def tearDown(self):
        self.temp.cleanup()

    def test_asset_path_stays_inside_assets_directory(self):
        os.environ["RABISH_ASSETS_DIR"] = str(self.assets)
        path = Path(asset_path("stockfish-arm64.so"))
        self.assertEqual(path.parent, self.assets.resolve())

    def test_asset_path_rejects_traversal(self):
        os.environ["RABISH_ASSETS_DIR"] = str(self.assets)
        with self.assertRaises(ValueError):
            asset_path("../outside.bin")

    def test_download_requires_https(self):
        with self.assertRaises(ValueError):
            download("http://example.com/file.bin", "file.bin")

    def test_runs_project_python_and_captures_stdout(self):
        script = self.root / "main.py"
        script.write_text("print('hello from test')", encoding="utf-8")
        result = run_file(str(script), str(self.assets), 1000)
        self.assertIn("hello from test", __import__("json").loads(result)["stdout"])

    def test_project_modules_do_not_leak_between_runs(self):
        first = self.root / "first"
        second = self.root / "second"
        first.mkdir()
        second.mkdir()
        (first / "helper.py").write_text("VALUE = 'first'", encoding="utf-8")
        (second / "helper.py").write_text("VALUE = 'second'", encoding="utf-8")
        (first / "main.py").write_text("import helper\nprint(helper.VALUE)", encoding="utf-8")
        (second / "main.py").write_text("import helper\nprint(helper.VALUE)", encoding="utf-8")
        import json
        result_a = json.loads(run_file(str(first / "main.py"), str(self.assets), 1000))
        result_b = json.loads(run_file(str(second / "main.py"), str(self.assets), 1000))
        self.assertIn("first", result_a["stdout"])
        self.assertIn("second", result_b["stdout"])

    def test_stops_python_bytecode_loop_at_deadline(self):
        script = self.root / "loop.py"
        script.write_text("while True:\n    pass\n", encoding="utf-8")
        result = __import__("json").loads(run_file(str(script), str(self.assets), 100))
        self.assertTrue(result["timed_out"])


if __name__ == "__main__":
    unittest.main()
