"""One length-framed invocation. The host independently validates every returned entry."""
import json
import os
import struct
import sys

import isolated_files as fs


def read_exact(stream, size):
    data = stream.read(size)
    if len(data) != size:
        raise EOFError()
    return data


def receive(reader):
    version, size = struct.unpack(">ii", read_exact(reader, 8))
    if version != 1 or not 0 <= size <= 1024 * 1024:
        raise ValueError("invalid request")
    code = read_exact(reader, size).decode()
    while True:
        length, = struct.unpack(">H", read_exact(reader, 2))
        if not length:
            return code
        path = fs.ROOT + "/" + read_exact(reader, length).decode()
        if fs.resolve(path) != path or not fs.local(path):
            raise ValueError("invalid name")
        size, = struct.unpack(">q", read_exact(reader, 8))
        if not -1 <= size <= fs.MAX_BYTES:
            raise ValueError("invalid size")
        node = fs.create(path, size == -1)
        if size > 0:
            node.resize(size)
            if reader.readinto(node.data) != size:
                raise EOFError()


def send(writer, result):
    data = result.encode()
    if len(data) > 1024 * 1024:
        data = b'{"error":"PYTHON_OUTPUT_TOO_LARGE"}'
    writer.write(struct.pack(">ii", 1, len(data)))
    writer.write(data)
    if "error" not in json.loads(data):
        for path in sorted(fs.nodes):
            if (not path.startswith(fs.ROOT + "/") or path == fs.CACHE
                    or path.startswith(fs.CACHE + "/")):
                continue
            name = path[len(fs.ROOT) + 1:].encode()
            contents = fs.nodes[path].data
            writer.write(struct.pack(">H", len(name)))
            writer.write(name)
            writer.write(struct.pack(">q", -1 if contents is None else len(contents)))
            if contents:
                writer.write(contents)
    writer.write(b"\x00\x00")
    writer.flush()


def run(fd):
    sys.dont_write_bytecode = True
    with os.fdopen(fd, "rb", closefd=False) as reader, os.fdopen(fd, "wb", closefd=False) as writer:
        fs.install()
        code = receive(reader)
        import isolated_http
        isolated_http.install(reader, writer)
        import executor
        send(writer, executor.execute(code, fs.ROOT))
