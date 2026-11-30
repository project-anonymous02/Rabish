"""Execution bridge for standalone Python tool projects."""
import contextlib
import io
import json
import os
import runpy
import sys
import time
import rabish as _rabish_api  # Load the trusted helper before adding project paths.
import traceback
from pathlib import Path

OUTPUT_LIMIT = 32 * 1024


class _BoundedText(io.StringIO):
    def write(self, value):
        remaining = OUTPUT_LIMIT - self.tell()
        if remaining > 0:
            super().write(str(value)[:remaining])
        return len(value)


def run_file(source_path, assets_path, timeout_ms=3000):
    source = Path(source_path).resolve()
    project = source.parent
    assets = Path(assets_path).resolve()
    assets.mkdir(parents=True, exist_ok=True)
    stdout, stderr = _BoundedText(), _BoundedText()
    started = time.monotonic()
    deadline = started + max(0.1, min(int(timeout_ms), 10000) / 1000.0)
    timed_out = False
    previous_cwd = os.getcwd()
    previous_path = list(sys.path)
    previous_modules = sys.modules.copy()
    previous_trace = sys.gettrace()
    previous_argv = list(sys.argv)
    previous_project_env = os.environ.get("RABISH_PROJECT_DIR")
    previous_assets_env = os.environ.get("RABISH_ASSETS_DIR")
    os.environ["RABISH_PROJECT_DIR"] = str(project)
    os.environ["RABISH_ASSETS_DIR"] = str(assets)
    sys.path.insert(0, str(project))
    sys.argv = [str(source)]

    def deadline_trace(frame, event, arg):
        if time.monotonic() >= deadline:
            raise TimeoutError("Python execution exceeded the time limit")
        return deadline_trace

    try:
        os.chdir(str(project))
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            sys.settrace(deadline_trace)
            runpy.run_path(str(source), run_name="__main__")
    except BaseException as exc:
        timed_out = isinstance(exc, TimeoutError) and "time limit" in str(exc)
        traceback.print_exc(file=stderr)
    finally:
        sys.settrace(previous_trace)
        sys.path[:] = previous_path
        sys.argv[:] = previous_argv
        sys.modules.clear()
        sys.modules.update(previous_modules)
        if previous_project_env is None:
            os.environ.pop("RABISH_PROJECT_DIR", None)
        else:
            os.environ["RABISH_PROJECT_DIR"] = previous_project_env
        if previous_assets_env is None:
            os.environ.pop("RABISH_ASSETS_DIR", None)
        else:
            os.environ["RABISH_ASSETS_DIR"] = previous_assets_env
        os.chdir(previous_cwd)

    return json.dumps({
        "stdout": stdout.getvalue(),
        "stderr": stderr.getvalue(),
        "timed_out": timed_out,
        "elapsed_ms": int((time.monotonic() - started) * 1000),
    })
