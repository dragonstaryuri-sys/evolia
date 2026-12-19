"""Small GET/HEAD adapters for the host's bounded HTTPS service. No direct sockets."""
import io
import json
import struct
import threading
import urllib.error
import urllib.request
import urllib.response
from email.message import Message
from http.client import responses

_lock = threading.Lock()


def install(reader, writer):
    import requests

    def fetch(method, url, headers, body):
        if body is not None or method not in ("GET", "HEAD"):
            raise OSError("PYTHON_NETWORK_REJECTED")
        clean = {}
        for key, value in headers.items():
            key = key.lower()
            if key in ("accept", "accept-language"):
                clean[key] = value
            elif key not in ("user-agent", "connection", "accept-encoding"):
                raise OSError("PYTHON_NETWORK_REJECTED")
        payload = json.dumps(dict(method=method, url=url, headers=clean)).encode()
        if len(payload) > 16384:
            raise OSError("PYTHON_NETWORK_REJECTED")
        with _lock:
            writer.write(struct.pack(">ii", 2, len(payload)))
            writer.write(payload)
            writer.flush()
            length, = struct.unpack(">I", reader.read(4))
            meta = json.loads(reader.read(length))
            length, = struct.unpack(">I", reader.read(4))
            data = reader.read(length)
            if "error" in meta:
                raise OSError(meta["error"])
            return meta["status"], meta["contentType"], data

    def send(session, request, **kwargs):
        try:
            status, media, data = fetch(request.method, request.url, request.headers, request.body)
        except OSError as error:
            raise requests.ConnectionError(str(error), request=request) from None
        result = requests.Response()
        result.url, result.request, result.status_code = request.url, request, status
        result.reason = responses.get(status, "")
        result._content, result._content_consumed = data, True
        result.raw = io.BytesIO(data)
        if media:
            result.headers["Content-Type"] = media
            result.encoding = requests.utils.get_encoding_from_headers(result.headers)
        return result

    def urlopen(url, data=None, timeout=None, **kwargs):
        request = url if isinstance(url, urllib.request.Request) else urllib.request.Request(url)
        try:
            status, media, body = fetch(request.get_method(), request.full_url,
                                        dict(request.header_items()), data if data is not None else request.data)
        except OSError as error:
            raise urllib.error.URLError(str(error)) from None
        headers = Message()
        if media:
            headers["Content-Type"] = media
        if status >= 400:
            raise urllib.error.HTTPError(request.full_url, status, responses.get(status, ""),
                                         headers, io.BytesIO(body))
        response = urllib.response.addinfourl(io.BytesIO(body), headers, request.full_url, status)
        response.reason = responses.get(status, "")
        return response

    requests.Session.send = send
    urllib.request.urlopen = urlopen
