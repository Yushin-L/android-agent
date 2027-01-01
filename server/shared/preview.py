import json
from collections import OrderedDict
import subprocess
import tempfile
import threading
from pathlib import Path

from store import Error, require

DOCUMENTS={".pdf",".docx",".xlsx",".pptx",".hwp",".hwpx",".csv",".tsv"}
TEXT={".md",".markdown",".txt",".json",".xml",".yaml",".yml",".toml",".log",".ini",".py",".java",".kt",".js",".ts",".jsx",".tsx",".css",".rs",".go",".sh",".c",".cpp",".h",".sql",".properties",".diff",".patch"}
slots=threading.BoundedSemaphore(2)


CACHE_BYTES = 32 * 1024 * 1024
CACHE_ENTRIES = 128
_cache = OrderedDict()
_lock = threading.Lock()
_pending = {}


def preview(blob,path,page):
    return json.loads(preview_bytes(blob,path,page))


def preview_bytes(blob,path,page):
    # Both endpoints authorize the immutable blob first. Never cache user paths,
    # mutable HTML assets, permissions or conversion failures.
    ext=Path(path).suffix.lower()
    require(ext in DOCUMENTS|TEXT,"이 형식은 다운로드해서 열 수 있습니다",415)
    require(type(page) is int and 1<=page<=100000,"페이지 오류")
    key=(blob,ext,page)
    with _lock:
        if key in _cache:
            _cache.move_to_end(key)
            return _cache[key]
        event=_pending.get(key)
        if event is None:
            _pending[key]=threading.Event()
    if event is not None:
        if event.wait(56):
            with _lock:
                if key in _cache:
                    return _cache[key]
        raise Error(429,"미리보기를 다시 요청하세요.")
    try:
        data=_convert(blob,ext,page)
        with _lock:
            if len(data)<=CACHE_BYTES:
                _cache[key]=data
                while len(_cache)>CACHE_ENTRIES or sum(map(len,_cache.values()))>CACHE_BYTES:
                    _cache.popitem(last=False)
        return data
    finally:
        with _lock:
            _pending.pop(key).set()


def _convert(blob,ext,page):
    require(slots.acquire(timeout=1),"문서를 여는 중입니다. 잠시 후 다시 시도하세요",429)
    try:
        command=["bwrap","--unshare-all","--die-with-parent","--new-session","--clearenv",
                 "--ro-bind","/usr","/usr","--symlink","usr/bin","/bin","--symlink","usr/lib","/lib",
                 "--ro-bind-try","/lib64","/lib64","--ro-bind","/etc/fonts","/etc/fonts",
                 "--ro-bind-try","/etc/libreoffice","/etc/libreoffice","--ro-bind-try","/var/cache/fontconfig","/var/cache/fontconfig",
                 "--symlink","/usr/lib/libreoffice/program/soffice.bin","/proc/self/exe",
                 "--setenv","SAL_USE_VCLPLUGIN","svp","--dev","/dev","--size","268435456","--tmpfs","/tmp",
                 "--setenv","HOME","/tmp","--setenv","LANG","C.UTF-8","--setenv","PATH","/usr/local/bin:/usr/bin",
                 "--ro-bind",str(blob),"/input"+ext,"--ro-bind",str(Path(__file__).with_name("preview_worker.py").resolve()),"/worker.py",
                 "--chdir","/tmp","prlimit","--cpu=45","--fsize=134217728","--","python3","/worker.py",ext,str(page)]
        with tempfile.TemporaryFile() as result:
            subprocess.run(command,stdout=result,stderr=subprocess.DEVNULL,timeout=55,check=True)
            require(result.tell()<=24*1024*1024,"미리보기가 너무 큽니다",413)
            result.seek(0)
            return result.read()
    except (OSError,ValueError,subprocess.SubprocessError):
        raise Error(422,"미리보기를 열 수 없습니다. 암호, 파일 형식 또는 문서 크기를 확인하세요.") from None
    finally:
        slots.release()
