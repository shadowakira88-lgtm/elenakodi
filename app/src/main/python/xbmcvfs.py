import os
import shutil
import ekhost


def translatePath(path):
    return ekhost.translate(path)


def exists(path):
    return os.path.exists(ekhost.translate(path))


def mkdir(path):
    try:
        os.mkdir(ekhost.translate(path))
        return True
    except OSError:
        return False


def mkdirs(path):
    try:
        os.makedirs(ekhost.translate(path), exist_ok=True)
        return True
    except OSError:
        return False


def delete(path):
    try:
        os.remove(ekhost.translate(path))
        return True
    except OSError:
        return False


def rmdir(path, force=False):
    try:
        shutil.rmtree(ekhost.translate(path))
        return True
    except OSError:
        return False


def rename(a, b):
    try:
        os.rename(ekhost.translate(a), ekhost.translate(b))
        return True
    except OSError:
        return False


def copy(a, b):
    try:
        shutil.copy(ekhost.translate(a), ekhost.translate(b))
        return True
    except OSError:
        return False


def listdir(path):
    p = ekhost.translate(path)
    dirs, files = [], []
    try:
        for n in sorted(os.listdir(p)):
            (dirs if os.path.isdir(os.path.join(p, n)) else files).append(n)
    except OSError:
        pass
    return dirs, files


class File(object):
    def __init__(self, path, mode="r"):
        self._p = ekhost.translate(path)
        self._m = mode
        self._f = None

    def _open(self):
        if self._f is None:
            m = self._m if "b" in self._m else self._m + "b"
            self._f = open(self._p, m.replace("rb", "rb"))
        return self._f

    def read(self, size=0):
        d = self._open().read(size) if size else self._open().read()
        try:
            return d.decode("utf-8")
        except UnicodeDecodeError:
            return d

    def readBytes(self, size=0):
        return bytearray(self._open().read(size) if size else self._open().read())

    def write(self, data):
        if isinstance(data, str):
            data = data.encode("utf-8")
        self._open().write(bytes(data))
        return True

    def size(self):
        try:
            return os.path.getsize(self._p)
        except OSError:
            return 0

    def close(self):
        if self._f:
            self._f.close()
            self._f = None

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


class Stat(object):
    def __init__(self, path):
        self._s = os.stat(ekhost.translate(path))

    def st_size(self):
        return self._s.st_size

    def st_mtime(self):
        return self._s.st_mtime
