"""Project asset and download helpers exposed to Rabish Tools Python scripts."""
import hashlib
import ipaddress
import os
import re
import socket
import tempfile
import urllib.parse
import urllib.request
from pathlib import Path

MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024


def _assets_root():
    root = Path(os.environ.get("RABISH_ASSETS_DIR", ".rabish-assets")).resolve()
    root.mkdir(parents=True, exist_ok=True)
    return root


def _validate_url(url):
    parsed = urllib.parse.urlparse(str(url))
    if parsed.scheme.lower() != "https" or not parsed.hostname:
        raise ValueError("Only public HTTPS download URLs are allowed")
    if parsed.username or parsed.password:
        raise ValueError("Credentials in download URLs are not allowed")
    try:
        addresses = socket.getaddrinfo(parsed.hostname, parsed.port or 443, type=socket.SOCK_STREAM)
    except OSError as exc:
        raise ValueError("Download host could not be resolved") from exc
    for item in addresses:
        address = ipaddress.ip_address(item[4][0].split("%", 1)[0])
        if not address.is_global:
            raise ValueError("Downloads to local or private network addresses are blocked")
    return parsed


class _SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        _validate_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download(url, filename=None, sha256=None, max_bytes=MAX_DOWNLOAD_BYTES):
    """Download an HTTPS file atomically into this tool's assets/ folder.

    Returns an absolute path. Pass sha256 to verify a trusted expected digest.
    """
    _validate_url(url)
    limit = int(max_bytes)
    if limit < 1 or limit > MAX_DOWNLOAD_BYTES:
        raise ValueError("max_bytes must be between 1 byte and 64 MiB")
    if filename is None:
        filename = Path(urllib.parse.unquote(urllib.parse.urlparse(url).path)).name
    filename = str(filename)
    if not filename or filename in (".", "..") or "/" in filename or "\\" in filename or "\x00" in filename:
        raise ValueError("filename must be a single safe file name")
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,120}", filename):
        raise ValueError("filename must contain only letters, numbers, dot, underscore or hyphen")

    root = _assets_root()
    target = (root / filename).resolve()
    if target.parent != root:
        raise ValueError("Asset path escapes the assets directory")
    fd, temporary = tempfile.mkstemp(prefix=".download-", dir=str(root))
    digest = hashlib.sha256()
    total = 0
    try:
        opener = urllib.request.build_opener(_SafeRedirect())
        request = urllib.request.Request(str(url), headers={"User-Agent": "RabishTools/1.0"})
        with opener.open(request, timeout=25) as response, os.fdopen(fd, "wb") as output:
            _validate_url(response.geturl())
            length = response.headers.get("Content-Length")
            if length is not None and int(length) > limit:
                raise ValueError("Download exceeds the configured size limit")
            while True:
                chunk = response.read(64 * 1024)
                if not chunk:
                    break
                total += len(chunk)
                if total > limit:
                    raise ValueError("Download exceeds the configured size limit")
                digest.update(chunk)
                output.write(chunk)
            output.flush()
            os.fsync(output.fileno())
        if sha256 and digest.hexdigest().lower() != str(sha256).lower():
            raise ValueError("SHA-256 checksum mismatch; downloaded file was discarded")
        os.replace(temporary, target)
        return str(target)
    except BaseException:
        try:
            os.close(fd)
        except OSError:
            pass
        try:
            os.unlink(temporary)
        except OSError:
            pass
        raise


def asset_path(filename):
    """Return a path to an already downloaded/imported asset."""
    name = str(filename)
    if not name or name.startswith(("/", "\\")) or ".." in Path(name).parts or "\\" in name:
        raise ValueError("Invalid asset path")
    root = _assets_root()
    target = (root / name).resolve()
    if root != target and root not in target.parents:
        raise ValueError("Asset path escapes the assets directory")
    return str(target)


def assets_dir():
    return str(_assets_root())
