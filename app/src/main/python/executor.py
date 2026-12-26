"""
Python executor for LastChat Python Workbench.
Provides safe code execution with stdout capture and error handling.
"""

import sys
import os
import json
from io import StringIO

def is_safe_path(filepath: str, working_dir: str) -> bool:
    """Check if the filepath is safely within the working_dir."""
    try:
        working_dir = os.path.realpath(working_dir)
        # If filepath doesn't exist yet, realpath might not fully resolve it if it's a new file,
        # but it will resolve the parent parts that do exist.
        abs_path = os.path.abspath(os.path.join(working_dir, filepath))
        real_path = os.path.realpath(abs_path)
        return os.path.commonpath([real_path, working_dir]) == working_dir
    except Exception:
        return False

class ScriptGlobals(dict):
    """Keep the existing plt shorthand without starting matplotlib for a calculation."""
    def __missing__(self, key):
        if key not in ("plt", "matplotlib"):
            raise KeyError(key)
        import matplotlib
        import matplotlib.pyplot as plt
        import matplotlib.font_manager as fm
        for path in (
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/NotoSansSC-Regular.otf",
            "/system/fonts/DroidSansFallback.ttf",
            "/system/product/fonts/NotoSansCJK-Regular.ttc",
            "/product/fonts/NotoSansCJK-Regular.ttc",
        ):
            if os.path.isfile(path):
                try:
                    fm.fontManager.addfont(path)
                    family = fm.FontProperties(fname=path).get_name()
                    plt.rcParams["font.sans-serif"] = [family, "sans-serif"]
                    plt.rcParams["axes.unicode_minus"] = False
                    break
                except (OSError, RuntimeError):
                    continue
        self.update(plt=plt, matplotlib=matplotlib)
        return self[key]


class Capture(StringIO):
    def write(self, value):
        if self.tell() + len(value) > 1024 * 1024:
            raise ValueError("PYTHON_OUTPUT_TOO_LARGE")
        return super().write(value)


def execute(code: str, working_dir: str) -> str:
    old_stdout, old_stderr = sys.stdout, sys.stderr
    sys.stdout, sys.stderr = output, errors = Capture(), Capture()
    response = {}
    try:
        os.chdir(working_dir)
        namespace = ScriptGlobals(__name__="__main__", __builtins__=__builtins__,
                                  WORKING_DIR=working_dir, os=os, sys=sys)
        try:
            compiled = compile(code, "<eval_python>", "eval")
        except SyntaxError:
            compiled = compile(code, "<eval_python>", "exec")
        result = eval(compiled, namespace)
        if result is not None:
            response["result"] = str(result)
        plt = sys.modules.get("matplotlib.pyplot")
        if plt is not None:
            figures = plt.get_fignums()
            for i, number in enumerate(figures):
                filename = f"figure_{i + 1}.png" if len(figures) > 1 else "figure.png"
                plt.figure(number).savefig(filename, dpi=150, bbox_inches="tight")
            plt.close("all")
    except Exception as error:
        response["error"] = f"{type(error).__name__}: {error}"
    finally:
        sys.stdout, sys.stderr = old_stdout, old_stderr
    if output.getvalue():
        response["stdout"] = output.getvalue()
    if errors.getvalue():
        response["stderr"] = errors.getvalue()
    if not response:
        response["result"] = "Executed successfully"
    return json.dumps(response)


def read_file(filepath: str, working_dir: str) -> str:
    if not is_safe_path(filepath, working_dir):
        return json.dumps({"error": "Access denied"})
    try:
        full_path = os.path.abspath(os.path.join(working_dir, filepath))
        with open(full_path, 'r', encoding='utf-8') as f:
            return json.dumps({"content": f.read()})
    except Exception as e:
        return json.dumps({"error": str(e)})

def write_file(filepath: str, content: str, working_dir: str) -> str:
    if not is_safe_path(filepath, working_dir):
        return json.dumps({"error": "Access denied"})
    try:
        full_path = os.path.abspath(os.path.join(working_dir, filepath))
        os.makedirs(os.path.dirname(full_path), exist_ok=True)
        with open(full_path, 'w', encoding='utf-8') as f:
            f.write(content)
        return json.dumps({"path": os.path.relpath(full_path, working_dir), "success": True})
    except Exception as e:
        return json.dumps({"error": str(e)})

def list_files(working_dir: str) -> str:
    try:
        working_dir = os.path.realpath(working_dir)
        files = []
        for root, _, filenames in os.walk(working_dir):
            for filename in filenames:
                full_path = os.path.join(root, filename)
                files.append({
                    "name": os.path.relpath(full_path, working_dir),
                    "size": os.path.getsize(full_path),
                    "mtime": os.path.getmtime(full_path)
                })
        return json.dumps({"files": files})
    except Exception as e:
        return json.dumps({"error": str(e)})
