"""Check the final APK(s), including all native targets referenced by the Python bootstrap."""
import ast
import re
import struct
import sys
from pathlib import Path
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}
LIBS = ("crypto_chaquopy", "ssl_chaquopy", "sqlite3_chaquopy", "crypto_python",
        "ssl_python", "sqlite3_python", "python3.11", "python3", "chaquopy_java",
        "c++_shared", "gfortran.so.3", "openblas")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def dex_classes(data):
    def uint(offset):
        return struct.unpack_from("<I", data, offset)[0]

    strings, types = uint(60), uint(68)
    count, start = uint(96), uint(100)
    for i in range(count):
        type_id = uint(start + i * 32)
        string_id = uint(types + type_id * 4)
        pos = uint(strings + string_id * 4)
        while data[pos] & 128:
            pos += 1
        yield data[pos + 1:data.index(b"\0", pos + 1)]


def verify(path):
    with ZipFile(path) as z:
        entries = set(z.namelist())
        require(len(entries) == len(z.namelist()), "duplicate ZIP paths")
        require(not any(p.startswith("assets/chaquopy/") for p in entries), "second runtime")
        for asset in ("executor.pyc", "isolated_runtime.pyc", "isolated_files.pyc",
                      "isolated_http.pyc", "java/original.pyc", "certifi/cacert.pem",
                      "matplotlib/mpl-data/matplotlibrc", "matplotlib/mpl-data/sample_data/s1045.ima.gz"):
            require("assets/py/" + asset in entries, asset)
        tree = ast.parse(z.read("assets/py/java/__init__.py"))
        assignment = next(n for n in tree.body if isinstance(n, ast.Assign)
                          and isinstance(n.targets[0], ast.Name) and n.targets[0].id == "_modules")
        index = ast.literal_eval(assignment.value.value)
        require(set(index) == ABIS, "bootstrap ABI set")
        abis = {p.split("/")[1] for p in entries if p.startswith("lib/")}
        expected = {abi for abi in ABIS if "_" + abi + "-" in path.name} or ABIS
        require(abis == expected, f"unexpected packaged ABIs {abis}")
        for abi in abis:
            for library in LIBS:
                name = f"lib/{abi}/lib{library}.so"
                require(name in entries, name)
            for item in index[abi].values():
                name = (f"assets/py/abi/{abi}/" if item.endswith(".pyc") else f"lib/{abi}/") + item
                require(name in entries, name)
        classes = set()
        for filename in entries:
            if not re.fullmatch(r"classes[0-9]*\.dex", filename):
                continue
            for name in dex_classes(z.read(filename)):
                require(name not in classes, f"duplicate class {name!r}")
                classes.add(name)
        require(b"Lme/rerere/rikkahub/data/ai/tools/python/IsolatedPythonService;" in classes,
                "missing isolated service in Debug APK")
        require(not any(c.startswith((b"Lme/rerere/evolia/pyprobe/", b"Lme/rerere/evolia/python/"))
                        for c in classes), "legacy component or probe")
        print(path.name, path.stat().st_size, "bytes", len(classes), "classes",
              {abi: len(index[abi]) for abi in sorted(abis)})


if __name__ == "__main__":
    if len(sys.argv) == 1:
        raise SystemExit("Pass one or more Gradle Debug APK paths")
    for apk in sys.argv[1:]:
        verify(Path(apk))
