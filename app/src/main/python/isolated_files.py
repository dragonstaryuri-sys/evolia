"""Python-level paths for one isolated interpreter. Android UID isolation is the security boundary.

Only /work is returned to the host. Native path APIs see Android's real filesystem,
never a descriptor for the host directory. Keep /tmp and runtime caches ephemeral.
"""
import builtins
import errno
import io
import itertools
import os
import posixpath
import shutil
import stat
import sys
import tempfile
import time
import zipfile

ROOT = "/work"
TEMP = "/tmp"
CACHE = ROOT + "/.matplotlib"
MAX_BYTES = 128 * 1024 * 1024
cwd = ROOT
nodes = {}
original_rmtree = shutil.rmtree
original_open, original_access = builtins.open, os.access
original_os_open, original_close, original_utime = os.open, os.close, os.utime
handles = {}
# Never pass these process-local indices to native code.
indices = itertools.count(1 << 29)
original_stat, original_lstat = os.stat, os.lstat
original_listdir, original_scandir = os.listdir, os.scandir
assets = None
resources = ()
used = 0


def resolve(path):
    if isinstance(path, int):
        return ""
    return posixpath.normpath(posixpath.join(cwd, os.fsdecode(path)))


def local(path):
    return path in (ROOT, TEMP) or path.startswith((ROOT + "/", TEMP + "/"))


def fail(code, path):
    raise OSError(code, os.strerror(code), path)


class Node:
    def __init__(self, directory=False):
        self.data = None if directory else bytearray()
        self.modified = time.time()

    def resize(self, size):
        global used
        if size < 0:
            fail(errno.EINVAL, None)
        delta = size - len(self.data)
        if used + delta > MAX_BYTES:
            fail(errno.ENOSPC, None)
        if delta > 0:
            if not self.data:
                self.data = bytearray(size)
            else:
                # Avoid allocating another file-sized buffer during sparse growth.
                block = bytes(min(65536, delta))
                while len(self.data) < size:
                    self.data.extend(block[:size - len(self.data)])
        elif delta < 0:
            del self.data[size:]
        used += delta
        self.modified = time.time()

    def __del__(self):
        global used
        if self.data is not None:
            used -= len(self.data)


def lookup(path, directory=None):
    node = nodes.get(path)
    if node is None:
        fail(errno.ENOENT, path)
    if directory is not None and directory != (node.data is None):
        fail(errno.ENOTDIR if directory else errno.EISDIR, path)
    return node


def create(path, directory=False):
    if not local(path) or "\0" in path:
        fail(errno.EACCES, path)
    if path in nodes:
        fail(errno.EEXIST, path)
    lookup(posixpath.dirname(path), True)
    if len(nodes) >= 8192:
        fail(errno.ENOSPC, path)
    nodes[path] = Node(directory)
    return nodes[path]


class Handle(io.RawIOBase):
    """Independent cursors over shared bytes, including files renamed while open."""
    def __init__(self, path, mode, node=None):
        self.name, self.mode = path, mode
        if node is not None:
            self.node = node
        elif "x" in mode or (path not in nodes and "r" not in mode):
            self.node = create(path)
        else:
            self.node = lookup(path, False)
        if node is None and "w" in mode:
            self.node.resize(0)
        self.pos = len(self.node.data) if "a" in mode else 0

    def readable(self):
        return "r" in self.mode or "+" in self.mode

    def writable(self):
        return "r" not in self.mode or "+" in self.mode

    def seekable(self):
        return True

    def seek(self, offset, whence=0):
        self._checkClosed()
        if whence not in (0, 1, 2):
            raise ValueError("invalid whence")
        new = (0, self.pos, len(self.node.data))[whence] + offset
        if new < 0:
            fail(errno.EINVAL, self.name)
        self.pos = new
        return new

    def tell(self):
        self._checkClosed()
        return self.pos

    def readinto(self, buffer):
        self._checkClosed()
        self._checkReadable()
        n = max(0, min(len(buffer), len(self.node.data) - self.pos))
        buffer[:n] = memoryview(self.node.data)[self.pos:self.pos + n]
        self.pos += n
        return n

    def truncate(self, size=None):
        self._checkClosed()
        self._checkWritable()
        size = self.pos if size is None else size
        self.node.resize(size)
        return size

    def write(self, data):
        self._checkClosed()
        self._checkWritable()
        data = memoryview(data).cast("B")
        if "a" in self.mode:
            self.pos = len(self.node.data)
        end = self.pos + len(data)
        if not data:
            return 0
        if self.pos == len(self.node.data):
            global used
            if used + len(data) > MAX_BYTES:
                fail(errno.ENOSPC, self.name)
            self.node.data.extend(data)
            used += len(data)
        else:
            if end > len(self.node.data):
                self.node.resize(end)
            self.node.data[self.pos:end] = data
        self.node.modified = time.time()
        self.pos = end
        return len(data)


def open_file(file, mode="r", buffering=-1, encoding=None, errors=None, newline=None,
              closefd=True, opener=None):
    name = resolve(file)
    if isinstance(file, int) and file in handles:
        if not closefd:
            raise io.UnsupportedOperation("closefd=False on virtual file descriptors")
        stream = handles.pop(file)
        if buffering:
            wrapper = io.BufferedRandom if "+" in mode else (
                io.BufferedReader if "r" in mode else io.BufferedWriter)
            stream = wrapper(stream, buffering if buffering > 1 else io.DEFAULT_BUFFER_SIZE)
    elif name.startswith(resources) and mode in ("r", "rb", "rt"):
        try:
            stream = io.BytesIO(assets.read(name[len(assets.filename) + 1:]))
        except KeyError:
            fail(errno.ENOENT, name)
        stream.name, stream.mode = name, mode
    elif local(name):
        if (len(set(mode)) != len(mode) or len(set(mode) & set("rwax")) != 1
                or set(mode) - set("rwaxbt+") or ("b" in mode and "t" in mode)
                or opener is not None or not closefd or (not buffering and "b" not in mode)):
            raise ValueError("invalid or unsupported open options")
        stream = Handle(name, mode)
        if buffering:
            wrapper = io.BufferedRandom if "+" in mode else (
                io.BufferedReader if "r" in mode else io.BufferedWriter)
            stream = wrapper(stream, buffering if buffering > 1 else io.DEFAULT_BUFFER_SIZE)
    else:
        if not isinstance(file, int) and any(c in mode for c in "wax+"):
            fail(errno.EACCES, name)
        return original_open(file, mode, buffering, encoding, errors, newline, closefd, opener)
    if "b" in mode:
        return stream
    text = io.TextIOWrapper(stream, encoding=encoding or "utf-8", errors=errors,
                            newline=newline, line_buffering=buffering == 1)
    text.mode = mode
    return text


def stat_file(path, *args, **kwargs):
    name = resolve(path)
    if local(name):
        node = lookup(name)
        kind = stat.S_IFDIR if node.data is None else stat.S_IFREG
        return os.stat_result((kind | 0o700, id(node), 0, 1, os.getuid(), os.getgid(),
                               len(node.data or b""), node.modified, node.modified, node.modified))
    if name.startswith(resources):
        info = assets.NameToInfo.get(name[len(assets.filename) + 1:])
        if info is not None:
            return os.stat_result((stat.S_IFREG | 0o444, 0, 0, 1, 0, 0, info.file_size, 0, 0, 0))
    return original_stat(path, *args, **kwargs)


def lstat(path, *args, **kwargs):
    if local(resolve(path)):
        return stat_file(path)
    return original_lstat(path, *args, **kwargs)


def listdir(path="."):
    name = resolve(path)
    if not local(name):
        return original_listdir(path)
    lookup(name, True)
    children = [posixpath.basename(p) for p in nodes if posixpath.dirname(p) == name]
    return list(map(os.fsencode, children)) if isinstance(os.fspath(path), bytes) else children


class Entry(os.PathLike):
    def __init__(self, parent, name):
        self.path, self.name = posixpath.join(parent, name), name

    def __fspath__(self):
        return self.path

    def stat(self, **kwargs):
        return stat_file(self.path)

    def is_dir(self, **kwargs):
        return posixpath.isdir(self.path)

    def is_file(self, **kwargs):
        return posixpath.isfile(self.path)

    def is_symlink(self):
        return False

    def inode(self):
        return self.stat().st_ino


class Scan:
    def __init__(self, path):
        self.entries = (Entry(path, name) for name in listdir(path))

    def __iter__(self):
        return self

    def __next__(self):
        return next(self.entries)

    def close(self):
        self.entries.close()

    __enter__ = __iter__

    def __exit__(self, *args):
        self.close()


def mkdir(path, mode=0o777, **kwargs):
    create(resolve(path), True)


def unlink(path, **kwargs):
    name = resolve(path)
    lookup(name, False)
    del nodes[name]


def rmdir(path, **kwargs):
    name = resolve(path)
    if name in (ROOT, TEMP, CACHE):
        fail(errno.EBUSY, path)
    lookup(name, True)
    if listdir(name):
        fail(errno.ENOTEMPTY, path)
    del nodes[name]


def rmtree(path, ignore_errors=False, onerror=None, *, dir_fd=None):
    name = resolve(path)
    if not local(name):
        return original_rmtree(path, ignore_errors, onerror, dir_fd=dir_fd)
    # CPython's fd-based walker cannot use virtual directory names.
    try:
        if name in (ROOT, TEMP, CACHE) or dir_fd is not None:
            fail(errno.EINVAL, path)
        for child in listdir(name):
            target = posixpath.join(name, child)
            if lookup(target).data is None:
                rmtree(target, ignore_errors, onerror)
            else:
                unlink(target)
        rmdir(name)
    except OSError:
        if not ignore_errors:
            if onerror is None:
                raise
            onerror(rmtree, path, sys.exc_info())


def rename(src, dst, **kwargs):
    global cwd
    a, b = resolve(src), resolve(dst)
    node = lookup(a)
    if a == b:
        return
    if not local(b) or a in (ROOT, TEMP, CACHE) or b in (ROOT, TEMP, CACHE) or b.startswith(a + "/"):
        fail(errno.EINVAL, dst)
    lookup(posixpath.dirname(b), True)
    if b in nodes:
        lookup(b, node.data is None)
        if node.data is None and listdir(b):
            fail(errno.ENOTEMPTY, dst)
    for path in list(nodes):
        if path == a or path.startswith(a + "/"):
            nodes[b + path[len(a):]] = nodes.pop(path)
    if cwd == a or cwd.startswith(a + "/"):
        cwd = b + cwd[len(a):]


def chdir(path):
    global cwd
    cwd_path = resolve(path)
    lookup(cwd_path, True)
    cwd = cwd_path


def open_descriptor(path, flags, mode=0o777, **kwargs):
    name = resolve(path)
    if not local(name):
        return original_os_open(path, flags, mode, **kwargs)
    if flags & os.O_CREAT:
        if name not in nodes or flags & os.O_EXCL:
            create(name)
    node = lookup(name, False)
    if flags & os.O_TRUNC:
        node.resize(0)
    if flags & os.O_RDWR:
        access = "a+b" if flags & os.O_APPEND else "r+b"
    elif flags & os.O_WRONLY:
        access = "ab" if flags & os.O_APPEND else "wb"
    else:
        access = "rb"
    handle = Handle(name, access, node)
    fd = next(indices)
    handles[fd] = handle
    return fd


def close_descriptor(fd):
    if fd in handles:
        handles.pop(fd).close()
    else:
        original_close(fd)


def descriptor_method(name, method):
    original = getattr(os, name)

    def dispatch(fd, *args, **kwargs):
        if fd in handles:
            return getattr(handles[fd], method)(*args, **kwargs)
        return original(fd, *args, **kwargs)

    setattr(os, name, dispatch)


def utime(path, times=None, *, ns=None, **kwargs):
    name = resolve(path)
    if not local(name):
        if ns is not None:
            return original_utime(path, ns=ns, **kwargs)
        return original_utime(path, times, **kwargs)
    lookup(name).modified = ns[1] / 1e9 if ns else times[1] if times else time.time()


class NamedTemp(tempfile._TemporaryFileWrapper):
    def close(self):
        if not self.file.closed:
            self.file.close()
            self._closer.close_called = True
            if self.delete:
                unlink(self.name)

    def __exit__(self, *args):
        self.close()


def named_temp(mode="w+b", buffering=-1, encoding=None, newline=None, suffix=None,
               prefix=None, dir=None, delete=True, *, errors=None):
    fd, path = tempfile.mkstemp(suffix, prefix, dir)
    stream = open_file(fd, mode, buffering, encoding, errors, newline)
    return NamedTemp(stream, path, delete)


def install():
    global assets, resources
    assets = zipfile.ZipFile(sys.path[0].split("/assets/py")[0])
    resources = tuple(sys.path[0] + "/" + sub for sub in
                      ("matplotlib/mpl-data/", "docx/templates/", "pptx/templates/", "font/", "certifi/"))
    nodes[ROOT], nodes[TEMP], nodes[CACHE] = Node(True), Node(True), Node(True)
    builtins.open = io.open = open_file
    os.getcwd, os.getcwdb = lambda: cwd, lambda: os.fsencode(cwd)
    os.chdir = chdir
    os.open, os.close, os.utime = open_descriptor, close_descriptor, utime
    for name, method in (("read", "read"), ("write", "write"), ("lseek", "seek"), ("ftruncate", "truncate")):
        descriptor_method(name, method)
    os.mkdir = mkdir
    os.unlink = os.remove = unlink
    os.rename = os.replace = rename
    os.rmdir = rmdir
    shutil.rmtree = rmtree
    os.stat, os.lstat = stat_file, lstat
    os.listdir = listdir
    os.scandir = lambda path=".": Scan(path) if local(resolve(path)) else original_scandir(path)
    os.access = lambda p, *a, **k: resolve(p) in nodes if local(resolve(p)) else original_access(p, *a, **k)
    os.environ.update(HOME=ROOT, TMPDIR=TEMP, MPLCONFIGDIR=CACHE, MPLBACKEND="Agg",
                      OPENPYXL_LXML="False")
    tempfile.tempdir = TEMP
    tempfile.NamedTemporaryFile = tempfile.TemporaryFile = named_temp
    with open_file(CACHE + "/matplotlibrc", "wb") as f:
        f.write(assets.read("assets/py/matplotlib/mpl-data/matplotlibrc"))
    # CPython's zip resource adapter tries to materialize the bundle with a real mkstemp.
    # Read the packaged data directly. The network proxy also verifies TLS independently.
    import certifi
    certifi.core.where = certifi.where = lambda: sys.path[0] + "/certifi/cacert.pem"
