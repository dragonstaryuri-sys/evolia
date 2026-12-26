"""Transform Chaquopy 17.1's merged assets into a read-only CPython distribution."""
import json
import re
import shutil
import sys
from pathlib import Path
from zipfile import ZipFile


def write(root, path, data):
    dest = root / path
    if not dest.resolve().is_relative_to(root.resolve()):
        raise ValueError(path)
    dest.parent.mkdir(parents=True, exist_ok=True)
    with dest.open("xb") as f:
        f.write(data)


def package(merged, output, libs):
    src = merged / "chaquopy"
    build = json.loads((src / "build.json").read_text(encoding="utf8"))
    if build["python_version"] != "3.11":
        raise RuntimeError("Revalidate the isolated Python bootstrap before changing Python versions")
    for dest in (output, libs):
        if dest.exists():
            shutil.rmtree(dest)
        dest.mkdir(parents=True)
    for path in merged.iterdir():
        if path != src:
            (shutil.copytree if path.is_dir() else shutil.copyfile)(path, output / path.name)
    py = output / "py"
    py.mkdir()
    for archive in ("bootstrap", "stdlib-common", "requirements-common", "app"):
        with ZipFile(src / (archive + ".imy")) as z:
            for path in z.namelist():
                if path.endswith("/"):
                    continue
                target = "java/original.pyc" if path == "java/__init__.pyc" else path
                write(py, target, z.read(path))
    if not (py / "mpl_toolkits/__init__.pyc").exists():
        write(py, "mpl_toolkits/__init__.py", b"")
    indexes = {}
    for abi in sorted(p.name for p in (src / "bootstrap-native").iterdir() if p.is_dir()):
        index = {}
        lib = libs / abi

        def extension(path, data):
            name = re.sub(r"(\.cpython-311)?\.so$", "", path).replace("/", ".")
            target = "libpy_ext_" + name + ".so"
            write(lib, target, data)
            index[name] = target

        native = src / "bootstrap-native" / abi
        for f in sorted(native.rglob("*.so")):
            extension(f.relative_to(native).as_posix(), f.read_bytes())
        for archive in ["stdlib", "requirements"]:
            with ZipFile(src / (archive + "-" + abi + ".imy")) as z:
                for path in z.namelist():
                    if path.endswith("/"):
                        continue
                    if path.startswith("chaquopy/lib/"):
                        filename = path.split("/")[-1]
                        # The app already provides libc++_shared.so.
                        if filename != "libc++_shared.so":
                            write(lib, filename if filename.endswith(".so") else filename + ".so", z.read(path))
                    elif path.endswith(".so"):
                        extension(path, z.read(path))
                    elif path.endswith(".pyc"):
                        # The numpy build configuration is specific to each ABI.
                        write(py, "abi/" + abi + "/" + path, z.read(path))
                        index[path[:-4].replace("/", ".")] = path
                    elif not path.endswith((".a", ".h")):
                        raise ValueError("Unmapped ABI resource " + path)
        if not {"java.chaquopy", "zlib", "numpy.core._multiarray_umath"} <= index.keys():
            raise ValueError("Incomplete native module index " + abi)
        indexes[abi] = index

    if set(indexes) != {"arm64-v8a", "armeabi-v7a", "x86_64"}:
        raise ValueError("Unexpected ABIs " + repr(indexes.keys()))
    bootstrap = Path(__file__).with_name("bootstrap.py").read_text(encoding="utf8")
    write(py, "java/__init__.py", bootstrap.replace("__INDEX__", repr(indexes)).encode())
    for path in ("java/original.pyc", "executor.pyc", "encodings/__init__.pyc"):
        if not (py / path).is_file():
            raise ValueError("Missing Python 3.11 bytecode " + path)


if __name__ == "__main__":
    package(*(Path(x) for x in sys.argv[1:]))
