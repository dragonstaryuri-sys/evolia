"""Loaded by zipimport before Chaquopy's Java bridge. All executable paths are APK-owned."""
import sys
import marshal
import _frozen_importlib_external as _ext

_lib = sys.path[1]
_abi = {"arm64": "arm64-v8a", "arm": "armeabi-v7a", "x86_64": "x86_64"}[_lib.rsplit("/", 1)[-1]]
_modules = __INDEX__[_abi]
_archive = __loader__


class _AbiCode:
    def __init__(self, path):
        self.path = "assets/py/abi/" + _abi + "/" + path

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        exec(marshal.loads(_archive.get_data(self.path)[16:]), module.__dict__)


class _NativeModules:
    @staticmethod
    def find_spec(fullname, path=None, target=None):
        entry = _modules.get(fullname)
        if not entry:
            return None
        if entry.endswith(".pyc"):
            loader = _AbiCode(entry)
            filename = _archive.archive + "/" + loader.path
        else:
            filename = _lib + "/" + entry
            loader = _ext.ExtensionFileLoader(fullname, filename)
        return _ext.spec_from_file_location(fullname, filename, loader=loader)


sys.meta_path.insert(0, _NativeModules)
exec(marshal.loads(_archive.get_data("assets/py/java/original.pyc")[16:]), globals())
