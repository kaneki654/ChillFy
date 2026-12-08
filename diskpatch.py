#!/usr/bin/env python3
"""On-disk xpui.spa patcher for SpotDev. Reliable: edits the real archive.
Usage:  python diskpatch.py               patch
        python diskpatch.py revert        restore the stock archive
        python diskpatch.py payload DIR   only write the payload files (used by ChillFy.exe and its build)
"""
import os, sys, shutil, zipfile
from pathlib import Path

SPOT = Path(os.environ["APPDATA"]) / "Spotify"
SPA = SPOT / "Apps" / "xpui.spa"
BAK = SPOT / "Apps" / "xpui.spa.bak"
LOFI_JS = None
PAYLOAD_FILE = Path(os.environ["LOCALAPPDATA"]) / "SpotDev" / "payload.html"
FENCES = (("<!--SPOTDEV:START-->", "<!--SPOTDEV:END-->"),
          ("<!--REA:START-->", "<!--REA:END-->"))
# Theme Studio order; any other theme/themes/*.css is appended alphabetically
THEME_ORDER = ("spotify", "lofi", "glossy", "apple", "neon", "terminal", "vinyl", "paper")


def theme_styles(here: Path) -> str:
    """Every theme/themes/<id>.css as <style data-cf-theme="<id>" media="not all">.
    All start switched off; the engine in lofi.js turns the saved one on before first paint."""
    d = here / "theme" / "themes"
    if not d.is_dir():
        return ""
    files = {p.stem: p for p in d.glob("*.css")
             if p.stem.replace("-", "").isalnum() and p.stem.islower()}
    ids = [t for t in THEME_ORDER if t in files] + sorted(t for t in files if t not in THEME_ORDER)
    out = []
    for t in ids:
        css = files[t].read_text("utf-8", "replace").replace("</style", "<\\/style")
        out.append('<style id="cf-theme-%s" data-cf-theme="%s" media="not all">%s</style>' % (t, t, css))
    print("  themes: %s (%d bytes)" % (", ".join(ids), sum(len(s) for s in out)))
    return "".join(out)


def get_payload() -> str:
    # build fresh from message.py WITH the theme css, then add theme/lofi.js
    here = Path(__file__).resolve().parent
    try:
        sys.path.insert(0, str(here))
        import message
        cfg = message.load_config()
        css_text = ""
        css_path = None
        try:
            css_path = message.find_css(cfg)
        except SystemExit:
            css_path = None
        if css_path is None and (here / "theme" / "theme.css").is_file():
            css_path = here / "theme" / "theme.css"
        if css_path is not None:
            css_text = css_path.read_text("utf-8", "replace")
            print("  theme css: %s (%d bytes)" % (css_path, len(css_text)))
        else:
            print("  theme css: none found")
        block = message.build_payload(cfg, css_text)
    except Exception as e:
        print("  (using saved payload.html; build_payload unavailable: %s)" % e)
        block = PAYLOAD_FILE.read_text("utf-8")

    js_path = here / "theme" / "lofi.js"
    if js_path.is_file():
        js = js_path.read_text("utf-8", "replace").replace("</", "<\\/")
        end = "<!--SPOTDEV:END-->"
        cut = block.rfind(end)
        global LOFI_JS
        LOFI_JS = js_path.read_text("utf-8", "replace")
        # themes go after #spotdev-theme (base) and before the engine that switches them
        tag = theme_styles(here) + "<script id=\"chillfy-lofi\" src=\"chillfy-lofi.js\"></script>"
        block = (block[:cut] + tag + block[cut:]) if cut != -1 else (block + tag)
        print("  lofi js: %s (%d bytes)" % (js_path, len(js)))
    return block


def strip_fences(html: str) -> str:
    for a, b in FENCES:
        while True:
            i = html.find(a)
            if i == -1:
                break
            j = html.find(b, i)
            if j == -1:
                break
            html = html[:i] + html[j + len(b):]
    return html


PROXY_MAX = 1_000_000   # message.py's chrome_elf.dll proxy is ~56 KB; Spotify's own is several MB


def undo_proxy() -> None:
    """Take out message.py's old chrome_elf.dll proxy if it is still installed.
    Only the proxy is ever replaced: after a Spotify update chrome_elf.dll.bak is the previous
    version, and copying it over the new DLL would leave Spotify with mismatched files."""
    elf = SPOT / "chrome_elf.dll"
    orig = SPOT / "chrome_elf_orig.dll"
    bak = SPOT / "chrome_elf.dll.bak"
    if not elf.is_file() or elf.stat().st_size < PROXY_MAX:
        src = orig if orig.is_file() else bak
        if src.is_file():
            try:
                shutil.copy2(src, elf)
                print("  restored stock chrome_elf.dll from %s" % src.name)
            except PermissionError:
                print("  ! chrome_elf.dll is locked (Spotify still running?) - skipping")
                return
    if orig.is_file() and elf.is_file() and elf.stat().st_size >= PROXY_MAX:
        try:
            orig.unlink()
            print("  removed chrome_elf_orig.dll")
        except PermissionError:
            pass


def is_patched(spa: Path) -> bool:
    try:
        with zipfile.ZipFile(spa) as z:
            return FENCES[0][0].encode() in z.read("index.html")
    except (OSError, KeyError, zipfile.BadZipFile):
        return False


def patch() -> int:
    if not SPA.is_file():
        print("no xpui.spa at %s" % SPA)
        return 1
    undo_proxy()
    payload = get_payload()
    if not payload.strip():
        print("payload is empty")
        return 1
    if not BAK.is_file() or not is_patched(SPA):
        # no backup yet, or Spotify updated itself and left a fresh stock archive: the old
        # backup would put the previous version's UI into the new Spotify, so replace it
        shutil.copy2(SPA, BAK)
        print("  backed up xpui.spa -> xpui.spa.bak (%d bytes)" % BAK.stat().st_size)
    # always rebuild from the pristine backup so patches never stack
    src = BAK
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        names = z.namelist()
        if "index.html" not in names:
            print("no index.html inside archive; members: %s" % names[:8])
            return 1
        blobs = {n: z.read(n) for n in names}
    blobs_stock_index = blobs["index.html"]
    html = blobs["index.html"].decode("utf-8", "replace")
    html = strip_fences(html)
    if "</head>" in html:
        html = html.replace("</head>", payload + "</head>", 1)
    elif "</body>" in html:
        html = html.replace("</body>", payload + "</body>", 1)
    else:
        html = html + payload
    blobs["index.html"] = html.encode("utf-8")
    try:
        dbg = Path(__file__).resolve().parent / "database"
        dbg.mkdir(exist_ok=True)
        (dbg / "xpui_index_stock.html").write_bytes(blobs_stock_index)
    except Exception as e:
        print("  (could not dump index.html: %s)" % e)

    tmp = SPA.with_suffix(".spa.tmp")
    with zipfile.ZipFile(tmp, "w") as out:
        for info in infos:
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            zi.internal_attr = info.internal_attr
            zi.create_system = info.create_system
            data = blobs[info.filename]
            if info.filename == "index.html":
                zi.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(zi, data)
        if LOFI_JS is not None:
            out.writestr(zipfile.ZipInfo("chillfy-lofi.js", date_time=infos[0].date_time), LOFI_JS.encode("utf-8"), compress_type=zipfile.ZIP_DEFLATED)
            print("  wrote chillfy-lofi.js into archive")
    try:
        tmp.replace(SPA)
    except PermissionError:
        print("  ! xpui.spa is locked (close Spotify, then re-run)")
        tmp.unlink(missing_ok=True)
        return 1

    # verify
    with zipfile.ZipFile(SPA) as z:
        back = z.read("index.html").decode("utf-8", "replace")
    ok = "<!--SPOTDEV:START-->" in back
    print("  patched xpui.spa -> %d bytes, payload %d bytes, marker present: %s"
          % (SPA.stat().st_size, len(payload.encode("utf-8")), ok))
    return 0 if ok else 1


def write_payload(out: Path) -> int:
    """Write the payload block and chillfy-lofi.js without touching Spotify.
    ChillFy.exe patches with these (launcher/ChillFy.cs), and launcher/build.py builds them into it."""
    payload = get_payload()
    if not payload.strip() or LOFI_JS is None:
        print("payload is empty")
        return 1
    out.mkdir(parents=True, exist_ok=True)
    # bytes, not text: the archive gets exactly these, \n line endings included
    (out / "payload.html").write_bytes(payload.encode("utf-8"))
    (out / "chillfy-lofi.js").write_bytes(LOFI_JS.encode("utf-8"))
    print("  wrote payload.html and chillfy-lofi.js to %s" % out)
    return 0


def revert() -> int:
    if BAK.is_file():
        try:
            shutil.copy2(BAK, SPA)
            print("  restored stock xpui.spa from backup")
            return 0
        except PermissionError:
            print("  ! xpui.spa is locked (close Spotify, then re-run)")
            return 1
    print("  no backup to restore")
    return 1


if __name__ == "__main__":
    print("spotdev disk-patch")
    print("  install: %s" % SPOT)
    if len(sys.argv) > 1 and sys.argv[1] in ("revert", "restore"):
        raise SystemExit(revert())
    if len(sys.argv) > 2 and sys.argv[1] == "payload":
        raise SystemExit(write_payload(Path(sys.argv[2])))
    raise SystemExit(patch())
