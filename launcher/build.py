#!/usr/bin/env python3
"""Build ChillFy.exe and write its update manifest.

    build.bat                                   next patch version (1.0.0 -> 1.0.1), then build
    build.bat --version 1.2.0                   build that version
    build.bat --keep-version                    rebuild the current version
    build.bat --notes "New themes"              what's new, shown in the update prompt
    (build.bat runs: python launcher\\build.py ...)

It writes:
    dist\\ChillFy.exe      the launcher, with the themes, the ad blocker and the download server inside
    dist\\manifest.json    the update manifest for this build
    manifest.json         the same, at the top of the repo

The version lives in spotdev.json, so the in-app "ChillFy Build x.y.z" label matches the exe.

Publishing an update on GitHub:
    1. Once: set "repo" in launcher\\release.json (for example "you/ChillFy"), then build.
       Builds made before that have updates turned off.
    2. Make a release tagged v<version> and attach dist\\ChillFy.exe and dist\\manifest.json.
       ChillFy.exe reads https://github.com/<repo>/releases/latest/download/manifest.json
       ten seconds after it starts, so publishing the release is publishing the update.
       (The repository must be public for that link to work without signing in.)

Needs node_modules (npm install), Windows' own .NET Framework 4 (csc.exe ships with
Windows), and Pillow only if launcher\\chillfy.ico is missing.
"""
import argparse
import datetime
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HERE = ROOT / "launcher"
OBJ = ROOT / "build"
APP = "ChillFy"
REFS = ("System.dll", "System.Core.dll", "System.Drawing.dll", "System.Windows.Forms.dll",
        "System.IO.Compression.dll", "System.IO.Compression.FileSystem.dll",
        "System.Management.dll", "System.Web.Extensions.dll")
SERVER_PACKAGES = ("express", "multer", "music-metadata", "node-id3")


def load(p):
    return json.loads(p.read_text("utf-8"))


def save(p, data):
    p.write_text(json.dumps(data, indent=2) + "\n", "utf-8")


def next_version(v):
    major, minor, patch = (int(x) for x in v.split("."))
    return "%d.%d.%d" % (major, minor, patch + 1)


def csc():
    windir = Path(os.environ.get("WINDIR", r"C:\Windows"))
    for fw in ("Framework64", "Framework"):
        p = windir / "Microsoft.NET" / fw / "v4.0.30319" / "csc.exe"
        if p.is_file():
            return p
    raise SystemExit("csc.exe not found; it comes with the .NET Framework 4 that Windows includes")


def channel(args, version):
    """(manifest URL baked into the exe, download URL written into the manifest)"""
    rel = load(HERE / "release.json")
    repo = (rel.get("repo") or "").strip()
    urls = []
    for key, override in (("manifest_url", args.manifest_url), ("download_url", args.download_url)):
        url = override if override is not None else (rel.get(key) or "")
        if "{repo}" in url and not repo:
            url = ""
        urls.append(url.format(repo=repo, version=version, name=APP))
    return urls[0], urls[1]


def build_payload(version):
    """The block diskpatch.py puts into Spotify, and chillfy-lofi.js, for this version."""
    sys.path.insert(0, str(ROOT))
    import message
    import diskpatch
    real = message.load_config
    message.load_config = lambda: dict(real(), version=version)   # the in-app label shows the exe's version
    html = diskpatch.get_payload()
    if not html.strip() or diskpatch.LOFI_JS is None:
        raise SystemExit("the payload came out empty")
    (OBJ / "payload.html").write_bytes(html.encode("utf-8"))
    (OBJ / "chillfy-lofi.js").write_bytes(diskpatch.LOFI_JS.encode("utf-8"))


def build_server_zip():
    """downloader\\*.js, package.json and node_modules, for portable mode. Fixed dates and order,
    so the same files give the same zip and ChillFy only unpacks it again when they change."""
    nm = ROOT / "node_modules"
    for pkg in SERVER_PACKAGES:
        if not (nm / pkg / "package.json").is_file():
            raise SystemExit("node_modules has no %s; run npm install first" % pkg)
    files = sorted((ROOT / "downloader").glob("*.js")) + [ROOT / "package.json", ROOT / "package-lock.json"]
    files += sorted(p for p in nm.rglob("*") if p.is_file())
    out = OBJ / "server.zip"
    with zipfile.ZipFile(out, "w") as z:
        for f in files:
            info = zipfile.ZipInfo(f.relative_to(ROOT).as_posix(), date_time=(2020, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, f.read_bytes(), compresslevel=9)
    return out, len(files)


def write_build_info(version, manifest_url):
    v4 = version + ".0"
    lit = manifest_url.replace("\\", "\\\\").replace('"', '\\"')
    (OBJ / "BuildInfo.cs").write_text("""// written by launcher/build.py
using System.Reflection;
[assembly: AssemblyTitle("ChillFy")]
[assembly: AssemblyProduct("ChillFy")]
[assembly: AssemblyDescription("Starts Spotify with ChillFy: themes, no ads, downloads")]
[assembly: AssemblyVersion("%s")]
[assembly: AssemblyFileVersion("%s")]
[assembly: AssemblyInformationalVersion("%s")]

namespace ChillFy
{
    static class BuildInfo
    {
        public const string Version = "%s";
        public const string ManifestUrl = "%s";
    }
}
""" % (v4, v4, version, version, lit), "utf-8")


def compile_exe(out_exe, icon):
    new = out_exe.with_name(out_exe.name + ".new")
    cmd = [str(csc()), "/nologo", "/target:winexe", "/platform:anycpu", "/optimize+", "/utf8output",
           "/codepage:65001", "/win32icon:" + str(icon), "/out:" + str(new)]
    cmd += ["/r:" + r for r in REFS]
    for path, name in ((OBJ / "payload.html", "payload.html"), (OBJ / "chillfy-lofi.js", "chillfy-lofi.js"),
                       (OBJ / "server.zip", "server.zip"), (icon, "chillfy.ico")):
        cmd.append("/resource:%s,%s" % (path, name))
    cmd += [str(HERE / "ChillFy.cs"), str(OBJ / "BuildInfo.cs")]
    r = subprocess.run(cmd, capture_output=True, encoding="utf-8", errors="replace")
    said = (r.stdout + r.stderr).strip()
    if r.returncode != 0:
        print(said)
        raise SystemExit("csc failed")
    if said:
        print(said)
    if out_exe.exists():
        try:
            out_exe.unlink()
        except PermissionError:
            # it's running: a running exe can be renamed, and ChillFy deletes *.old on its next start
            aside = out_exe.with_name("%s.%d.old" % (out_exe.name, int(time.time())))
            out_exe.rename(aside)
            print("  %s was running; the old copy is %s until ChillFy starts again" % (out_exe.name, aside.name))
    new.rename(out_exe)


def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser(description="Build ChillFy.exe and its update manifest.")
    ap.add_argument("--version", help="build this version (x.y.z)")
    ap.add_argument("--keep-version", action="store_true", help="rebuild the current version")
    ap.add_argument("--notes", default="", help="what's new, shown in the update prompt")
    ap.add_argument("--out", default=str(ROOT / "dist"), help="output folder (default dist)")
    ap.add_argument("--manifest-url", help="override release.json: where ChillFy.exe looks for updates")
    ap.add_argument("--download-url", help="override release.json: where the manifest says this exe is")
    ap.add_argument("--no-write", action="store_true", help="test build: leave spotdev.json and ./manifest.json alone")
    args = ap.parse_args()

    cfg_path = ROOT / "spotdev.json"
    cfg = load(cfg_path)
    current = cfg.get("version", "1.0.0")
    version = args.version or (current if args.keep_version else next_version(current))
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise SystemExit("versions look like 1.2.3, not %r" % version)
    if not args.no_write and version != current:
        cfg["version"] = version
        save(cfg_path, cfg)
    print("%s %s" % (APP, version))

    shutil.rmtree(OBJ, ignore_errors=True)
    OBJ.mkdir()
    out_dir = Path(args.out).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    icon = HERE / "chillfy.ico"
    if not icon.is_file():
        subprocess.run([sys.executable, str(HERE / "make_icon.py")], check=True)

    manifest_url, download_url = channel(args, version)
    print("  payload")
    build_payload(version)
    zip_path, count = build_server_zip()
    print("  server bundle: %d files, %.1f MB" % (count, zip_path.stat().st_size / 1048576.0))
    write_build_info(version, manifest_url)
    exe = out_dir / (APP + ".exe")
    compile_exe(exe, icon)

    size, digest = exe.stat().st_size, sha256(exe)
    manifest = {
        "name": APP,
        "version": version,
        "released": datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
        "url": download_url,
        "size": size,
        "sha256": digest,
        "notes": args.notes,
    }
    save(out_dir / "manifest.json", manifest)
    if not args.no_write:
        save(ROOT / "manifest.json", manifest)

    print("  %s  %.1f MB  sha256 %s" % (exe, size / 1048576.0, digest))
    print("  %s" % (out_dir / "manifest.json"))
    if manifest_url:
        print("  updates: ChillFy.exe checks %s" % manifest_url)
        print("  publish: release v%s with %s.exe and manifest.json attached" % (version, APP))
    else:
        print("  updates are off in this build: set \"repo\" in launcher\\release.json and build again")


if __name__ == "__main__":
    main()
