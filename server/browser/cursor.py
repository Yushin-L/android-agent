"""Publish the current X11 cursor and hotspot on startup and shape changes."""
import base64
import ctypes as c
import json
import struct
import zlib


class CursorImage(c.Structure):
    _fields_ = [
        ("x", c.c_short), ("y", c.c_short),
        ("width", c.c_ushort), ("height", c.c_ushort),
        ("xhot", c.c_ushort), ("yhot", c.c_ushort),
        ("serial", c.c_ulong), ("pixels", c.POINTER(c.c_ulong)),
    ]


def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))


def snapshot(image):
    w, h = image.width, image.height
    if not (0 < w <= 128 and 0 < h <= 128 and image.xhot < w and image.yhot < h):
        return None
    raw = bytearray()
    for y in range(h):
        raw.append(0)  # PNG scanline filter
        for pixel in image.pixels[y*w:(y+1)*w]:
            alpha = pixel >> 24 & 255
            for shift in (16, 8, 0):
                channel = pixel >> shift & 255
                raw.append(min(255, (channel*255 + alpha//2)//alpha) if alpha else 0)
            raw.append(alpha)
    header = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
    return dict(png=base64.b64encode(png).decode("ascii"), x=image.xhot, y=image.yhot)


def main():
    x11 = c.CDLL("libX11.so.6")
    fixes = c.CDLL("libXfixes.so.3")
    x11.XOpenDisplay.restype = c.c_void_p
    display = c.c_void_p(x11.XOpenDisplay(None))
    if not display:
        raise RuntimeError("X11 display unavailable")
    major, minor = c.c_int(5), c.c_int(0)
    if not fixes.XFixesQueryVersion(display, c.byref(major), c.byref(minor)):
        raise RuntimeError("XFixes unavailable")
    x11.XDefaultRootWindow.restype = c.c_ulong
    root = c.c_ulong(x11.XDefaultRootWindow(display))
    fixes.XFixesSelectCursorInput(display, root, c.c_ulong(1))
    fixes.XFixesGetCursorImage.restype = c.POINTER(CursorImage)
    event = (c.c_long * 24)()  # XEvent union
    previous = -1
    while True:
        ptr = fixes.XFixesGetCursorImage(display)
        if ptr:
            try:
                if ptr.contents.serial != previous:
                    previous = ptr.contents.serial
                    print(json.dumps(snapshot(ptr.contents)), flush=True)
            finally:
                x11.XFree(ptr)
        x11.XNextEvent(display, c.byref(event))
        while x11.XPending(display):
            x11.XNextEvent(display, c.byref(event))


if __name__ == "__main__":
    main()
