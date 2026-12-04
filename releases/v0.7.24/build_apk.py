"""Merge the current camera and audio features into the signed v0.7.21 baseline."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
BASELINE = json.loads((HERE / "baseline.json").read_text())
PACKAGE = "com.draborneagle.draborntranslate.v5"
DEX = re.compile(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex")
LIBRARIES = {
    "dexlib2.jar": (
        "org/smali/dexlib2/2.5.2/dexlib2-2.5.2.jar",
        "5a5c8982d8bd7d6e3bb1a0713049e3c78b719ec32b20f6b619885cec30a0dd61",
    ),
    "guava.jar": (
        "com/google/guava/guava/27.1-android/guava-27.1-android.jar",
        "686404f2d1d4d221911f96bd627ff60dac2226a5dfa6fb8ba517073eb97ec0ef",
    ),
}
CAMERA_LIBS = ("libimage_processing_util_jni.so", "libsurface_util_jni.so")
SPEECH_FILES = {"decoder.onnx", "encoder.onnx", "joiner.onnx", "tokens.txt", "gta-names.txt"}
SHARED_AUDIO_ASSETS = {
    "gta-spoken-index.bin.gz", "silero_vad.onnx", "zipformer-en.vocab",
    "ONNX-LICENSE", "SHERPA-LICENSE", "SILERO-LICENSE",
}


def preserve(entry):
    if entry.startswith("assets/dexopt/") or entry.endswith("/libdraborn_live_mt.so"):
        return False
    if entry.startswith("assets/live-audio/"):
        return entry.removeprefix("assets/live-audio/") in SHARED_AUDIO_ASSETS
    return True


def run(*args, output=False):
    return subprocess.run([str(value) for value in args], check=True, text=True, capture_output=output).stdout


def checksum(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(path, url, expected):
    if path.is_file() and checksum(path) == expected:
        return
    pending = path.with_suffix(path.suffix + ".part")
    try:
        run("curl", "-fsSL", "--retry", 3, "--max-time", 300, "-o", pending, url)
        if checksum(pending) != expected:
            raise ValueError(f"SHA-256 mismatch for {path.name}")
        pending.replace(path)
    finally:
        pending.unlink(missing_ok=True)


def resources(aapt2, apk):
    dump = run(aapt2, "dump", "resources", apk, output=True)
    ids = {name: value for value, name in re.findall(r"^\s*resource (0x[0-9a-f]+) (\S+)", dump, re.M)}
    if not ids or f"Package name={PACKAGE} id=7f" not in dump:
        raise ValueError(f"Application resources missing in {apk.name}")
    return ids


def prepare(work, sdk):
    work.mkdir(parents=True, exist_ok=True)
    base = work / "base.apk"
    fetch(base, BASELINE["url"], BASELINE["sha256"])
    details = run(sdk / "apksigner", "verify", "--print-certs", base, output=True)
    if f"certificate SHA-256 digest: {BASELINE['certificate']}" not in details:
        raise ValueError("Unexpected v0.7.21 signing certificate")
    ids = resources(sdk / "aapt2", base)
    (work / "resource-ids.txt").write_text(
        "".join(f"{PACKAGE}:{name} = {value}\n" for name, value in sorted(ids.items())),
        encoding="utf-8",
    )


def dex_files(apk, target):
    target.mkdir()
    for name in apk.namelist():
        if DEX.fullmatch(name):
            (target / name).write_bytes(apk.read(name))


def copy_entry(source, target, entry):
    original = source.getinfo(entry)
    info = ZipInfo(entry, original.date_time)
    info.compress_type = original.compress_type
    info.external_attr = original.external_attr
    with source.open(original) as reader, target.open(info, "w") as writer:
        shutil.copyfileobj(reader, writer, length=1024 * 1024)


def application_entries(apk, prefixes):
    return {entry.filename: (entry.CRC, entry.file_size) for entry in apk.infolist()
            if not entry.is_dir() and entry.filename.startswith(prefixes)}


def assemble(work, compiled, output, sdk, emulator):
    base = work / "base.apk"
    if checksum(base) != BASELINE["sha256"]:
        raise ValueError("Run prepare with the signed v0.7.21 APK")
    before = resources(sdk / "aapt2", base)
    after = resources(sdk / "aapt2", compiled)
    moved = [name for name, value in before.items() if after.get(name) != value]
    if moved:
        raise ValueError(f"Resource IDs changed. Rebuild with -PbaselineResourceIds. Examples: {moved[:5]}")
    print(f"Verified {len(before)} released resource IDs.", flush=True)

    for filename, (coordinate, digest) in LIBRARIES.items():
        fetch(work / filename, f"https://repo.maven.apache.org/maven2/{coordinate}", digest)
    classpath = f"{work / 'dexlib2.jar'}:{work / 'guava.jar'}"
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="android-delta-", dir=work) as tmp:
        temp = Path(tmp)
        with ZipFile(base) as baseline, ZipFile(compiled) as camera:
            dex_files(baseline, temp / "baseline")
            dex_files(camera, temp / "compiled")
            run("javac", "--release", 17, "-cp", classpath, "-d", temp, HERE / "PortalDelta.java")
            run("java", "-Xmx2g", "-cp", f"{temp}:{classpath}", "PortalDelta",
                temp / "baseline", temp / "compiled", temp / "dex")
            abi = "x86_64" if emulator else "arm64-v8a"
            camera_libs = {f"lib/{abi}/{name}" for name in CAMERA_LIBS}
            with ZipFile(temp / "merged.apk", "w", compression=ZIP_DEFLATED, compresslevel=4) as apk:
                for entry in sorted(application_entries(baseline, ("assets/", "lib/"))):
                    if preserve(entry) and (not emulator or not entry.startswith("lib/")):
                        copy_entry(baseline, apk, entry)
                for entry in camera.namelist():
                    if entry.startswith(("res/", "META-INF/")) or entry in ("AndroidManifest.xml", "resources.arsc") \
                            or entry.startswith("assets/live-voice/") or entry == "assets/live-audio/NOTICE" \
                            or entry in camera_libs or emulator and entry.startswith("lib/") and preserve(entry):
                        if not re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", entry, re.I):
                            copy_entry(camera, apk, entry)
                for dex in sorted((temp / "dex").iterdir()):
                    apk.write(dex, dex.name)
            run(sdk / "zipalign", "-f", "-P", 16, 4, temp / "merged.apk", temp / "aligned.apk")
            with ZipFile(temp / "aligned.apk") as apk:
                released = application_entries(baseline, ("assets/",) if emulator else ("assets/", "lib/"))
                preserved = {entry: digest for entry, digest in released.items() if preserve(entry)}
                actual = application_entries(apk, ("assets/", "lib/"))
                if any(actual.get(entry) != digest for entry, digest in preserved.items()):
                    raise ValueError("Released assets or native libraries changed")
                if not camera_libs <= actual.keys():
                    raise ValueError("Camera native libraries are missing")
                required = {f"assets/live-voice/{name}" for name in SPEECH_FILES}
                if not required <= actual.keys() or f"lib/{abi}/libsherpa-onnx-jni.so" not in actual:
                    raise ValueError("The streaming speech model or runtime is missing")
                obsolete = actual.keys() - {"assets/live-audio/NOTICE"}
                if any(not preserve(entry) for entry in obsolete):
                    raise ValueError("An old live-audio model was packaged")
                print(f"Verified {len(preserved)} preserved assets and libraries and the new speech model.", flush=True)
        shutil.move(temp / "aligned.apk", output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-tools", type=Path, required=True)
    parser.add_argument("--work", type=Path, required=True)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("prepare")
    assemble_parser = commands.add_parser("assemble")
    assemble_parser.add_argument("compiled", type=Path)
    assemble_parser.add_argument("output", type=Path)
    assemble_parser.add_argument("--emulator", action="store_true")
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.work, args.android_tools)
    else:
        assemble(args.work, args.compiled, args.output, args.android_tools, args.emulator)


if __name__ == "__main__":
    main()
