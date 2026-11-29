"""Build DraBornTranslate 0.7.18 with the published 0.7.17 APK as its runtime baseline."""
import argparse
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from manifest import extend_manifest
from build_mission_index import build as build_mission_index

HERE = Path(__file__).resolve().parent
APP = HERE.parents[1] / "app"
SOURCES = APP / "src/main/java/com/draborneagle/draborntranslate/liveaudio"
ASSETS = APP / "src/main/assets/live-audio"
RUNTIME = json.loads((HERE / "runtime.json").read_text())
CERT = "2a1caa144d305716f2b60238ddf9cd0114843adf765cf71c829daa7cad3618d5"
PACKAGE = "com.draborneagle.draborntranslate.v5"
DEX_NAMES = re.compile(r"^classes(?:[2-9]\d*)?\.dex$")


def run(*command, capture=False):
    return subprocess.run([str(arg) for arg in command], check=True, text=True, capture_output=capture).stdout


def digest(path):
    with path.open("rb") as handle:
        return file_digest(handle, "sha256").hexdigest()


def require_digest(path, key):
    if not path.is_file() or digest(path) != RUNTIME[key]["sha256"]:
        raise ValueError(f"SHA-256 did not match: {key}")
    return path


def fetch_runtime(cache, name):
    target = cache / name
    if target.exists():
        return require_digest(target, name)
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=cache, prefix=name + ".", delete=False) as temp:
        staged = Path(temp.name)
        try:
            request = urllib.request.Request(RUNTIME[name]["url"], headers={"User-Agent": "DraBornTranslate/0.7.18"})
            with urllib.request.urlopen(request, timeout=120) as response:
                shutil.copyfileobj(response, temp, length=128 * 1024)
            temp.flush()
            require_digest(staged, name)
            os.replace(staged, target)
        finally:
            staged.unlink(missing_ok=True)
    return target


def verify_signature(apk, tools):
    certs = run(tools / "apksigner", "verify", "--print-certs", apk, capture=True)
    if f"certificate SHA-256 digest: {CERT}" not in certs:
        raise ValueError("Signing certificate does not match v0.7.17")


def prepare_dex(args, work, base, sherpa):
    dexes = work / "dex"
    dexes.mkdir()
    with ZipFile(base) as apk:
        original = [Path(apk.extract(name, dexes)) for name in apk.namelist() if DEX_NAMES.fullmatch(name)]
    with ZipFile(sherpa) as apk:
        sdk_jar = Path(apk.extract("classes.jar", work / "sherpa"))
    jars = []
    for dex in original:
        target = dex.with_suffix(".jar")
        run(args.dex2jar, "-f", "-o", target, dex)
        jars.append(target)
    stdlib = args.kotlin_libs / "kotlin-stdlib-2.0.21.jar"
    if not stdlib.is_file():
        raise ValueError("Gradle 8.14.3 Kotlin 2.0.21 libraries are required")
    classes = work / "classes"
    classpath = os.pathsep.join(map(str, (stdlib, args.android_jar, sdk_jar, *jars)))
    run("java", "-cp", args.kotlin_libs / "*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-Xskip-metadata-version-check", "-Xfriend-paths=" + ",".join(map(str, jars)),
        "-module-name", "app", "-jvm-target", "1.8", "-classpath", classpath, "-d", classes,
        *sorted(SOURCES.glob("*.kt")))
    payload = work / "live.jar"
    with ZipFile(payload, "w", compression=ZIP_DEFLATED) as jar:
        for path in sorted(classes.rglob("*.class")):
            jar.write(path, path.relative_to(classes).as_posix())
    new_dex = work / "new"
    new_dex.mkdir()
    run(args.android_tools / "d8", "--release", "--min-api", 29, "--lib", args.android_jar,
        *(arg for jar in jars for arg in ("--classpath", jar)), "--output", new_dex, payload, sdk_jar)
    run("javac", "-cp", args.dexlib, "-d", work, HERE / "HomeDex.java")
    home_dex = {}
    for dex in original:
        patched = dex.with_suffix(".patched")
        run("java", "-cp", os.pathsep.join((str(work), args.dexlib)), "HomeDex", dex, patched)
        if patched.is_file():
            home_dex[dex.name] = patched
    if len(home_dex) != 1:
        raise ValueError("Expected exactly one launcher DEX")
    next_index = len(original) + 1
    new_files = sorted(new_dex.glob("classes*.dex"))
    if not new_files:
        raise ValueError("Audio module DEX was not produced")
    return home_dex, {f"classes{i}.dex": path for i, path in enumerate(new_files, next_index)}


def assemble(base, output, replacements, additions, sherpa, models):
    with ZipFile(base) as apk, ZipFile(output, "w", compression=ZIP_DEFLATED, compresslevel=4, allowZip64=False) as result:
        for entry in apk.infolist():
            if re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", entry.filename, re.I):
                continue
            if entry.filename == "AndroidManifest.xml":
                result.writestr(entry, extend_manifest(apk.read(entry)))
            elif entry.filename in replacements:
                result.writestr(entry, replacements[entry.filename].read_bytes())
            else:
                with apk.open(entry) as source, result.open(entry, "w") as target:
                    shutil.copyfileobj(source, target, length=128 * 1024)
        for name, path in additions.items():
            result.write(path, name)
        with ZipFile(sherpa) as library:
            native = "lib/arm64-v8a/libsherpa-onnx-jni.so"
            result.writestr(native, library.read("jni/arm64-v8a/libsherpa-onnx-jni.so"), compress_type=ZIP_STORED)
        for name, model in models.items():
            result.write(model, "assets/live-audio/" + name, compress_type=ZIP_STORED)
        for asset in sorted(ASSETS.iterdir()):
            if asset.is_file():
                result.write(asset, "assets/live-audio/" + asset.name)


def sign(keys, aligned, signed, tools, work):
    with ZipFile(keys) as bundle:
        key = work / "release.jks"
        password = work / "password.txt"
        key.touch(mode=0o600, exist_ok=False)
        password.touch(mode=0o600, exist_ok=False)
        key.write_bytes(bundle.read("DraBornTranslate-v5-release.jks"))
        password.write_bytes(bundle.read("imza-parolasi.txt").strip() + b"\n")
    run(tools / "apksigner", "sign", "--ks", key, "--ks-key-alias", "draborntranslate-v5",
        "--ks-pass", f"file:{password}", "--v4-signing-enabled", "false", "--out", signed, aligned)
    verify_signature(signed, tools)


def build(args):
    base = require_digest(args.base, "base.apk") if args.base else fetch_runtime(args.cache, "base.apk")
    sherpa = fetch_runtime(args.cache, "sherpa.aar")
    model_files = {name: fetch_runtime(args.cache, name) for name in ("silero_vad.onnx", "gtcrn_simple.onnx")}
    ced = fetch_runtime(args.cache, "ced.tar.bz2")
    verify_signature(base, args.android_tools)
    with tempfile.TemporaryDirectory(prefix="draborn-live-") as directory:
        work = Path(directory)
        member = "sherpa-onnx-ced-tiny-audio-tagging-2024-04-19/model.int8.onnx"
        model_files["ced-tiny-int8.onnx"] = work / "ced-tiny-int8.onnx"
        with tarfile.open(ced) as archive, archive.extractfile(member) as source, model_files["ced-tiny-int8.onnx"].open("wb") as output:
            shutil.copyfileobj(source, output, length=128 * 1024)
        if args.gta_text_zip is not None:
            index = work / "gta-spoken-index.bin.gz"
            count = build_mission_index(base, args.gta_text_zip, index)
            print(f"Indexed {count} distinct GTA 6 dialogue fingerprints.", flush=True)
            model_files[index.name] = index
        elif (HERE / "gta-spoken-index.bin.gz").is_file():
            index = HERE / "gta-spoken-index.bin.gz"
            if digest(index) != "d55bfa5fc6b411324d16aa8309be4dbce4246e8ddcc731f9208d10a880f6611a":
                raise ValueError("Unexpected GTA 6 speech index checksum")
            model_files[index.name] = index
        home_dex, live_dex = prepare_dex(args, work, base, sherpa)
        plain = work / "plain.apk"
        aligned = work / "aligned.apk"
        signed = work / "signed.apk"
        assemble(base, plain, home_dex, live_dex, sherpa, model_files)
        run(args.android_tools / "zipalign", "-f", "-P", 16, 4, plain, aligned)
        final = aligned
        if args.keystore_zip:
            sign(args.keystore_zip, aligned, signed, args.android_tools, work)
            final = signed
        run(args.android_tools / "zipalign", "-c", "-P", 16, 4, final)
        version = run(args.android_tools / "aapt", "dump", "badging", final, capture=True)
        if f"name='{PACKAGE}' versionCode='36' versionName='0.7.18'" not in version:
            raise ValueError("Unexpected package metadata")
        args.output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(final, args.output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--base", type=Path)
    parser.add_argument("--gta-text-zip", type=Path, help="Optional English GTA 6 archive with all_rows.tsv")
    parser.add_argument("--cache", type=Path, required=True)
    for name in ("android-tools", "android-jar", "kotlin-libs", "dex2jar"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--dexlib", required=True, help="Classpath with Dexlib2 2.5.2, Guava and JSR305")
    parser.add_argument("--keystore-zip", type=Path)
    build(parser.parse_args())
