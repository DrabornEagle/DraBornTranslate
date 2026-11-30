"""Build and check a live audio update over its published, signed baseline."""
import argparse
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "app/src/main/java/com/draborneagle/draborntranslate"
CERT = "2a1caa144d305716f2b60238ddf9cd0114843adf765cf71c829daa7cad3618d5"
VERSIONS = {
    "0.7.19": ("0.7.18", 36, "159607d79351f16ff40f279cb3e29599242fa3106b88d81847ac1216a972eae4"),
    "0.7.20": ("0.7.19", 37, "fe18cc93cab26923462b5db12b8255e1a3c535050bb5e48dbad9fac006bd08e4"),
    "0.7.21": ("0.7.20", 38, "ada77f1eb177363609fe2448eb8fd1a0c474c8d30a6d14be86e0c407dd46d010"),
}
DEX = re.compile(r"classes(?:[0-9]+)?\.dex$")
SIGNATURE = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))$", re.I)
manifest_version = runpy.run_path(str(HERE.parent / "v0.7.17/manifest.py"))["manifest_version"]


def run(*command, capture=False, cwd=None):
    return subprocess.run([str(arg) for arg in command], check=True, text=True,
                          capture_output=capture, cwd=cwd).stdout


def verify_signature(apk, tools):
    result = run(tools / "apksigner", "verify", "--print-certs", apk, capture=True)
    if f"certificate SHA-256 digest: {CERT}" not in result:
        raise ValueError("Expected the original v5 signing certificate")


def compile_overlay(args, work):
    baseline = work / "baseline"
    overlay = work / "overlay"
    baseline.mkdir()
    overlay.mkdir()
    with ZipFile(args.base) as apk:
        originals = [Path(apk.extract(name, baseline)) for name in apk.namelist() if DEX.fullmatch(name)]
    jars = []
    for dex in originals:
        jar = dex.with_suffix(".jar")
        run(args.dex2jar, "-f", "-o", jar, dex)
        jars.append(jar)
    classes = work / "classes"
    stdlib = args.kotlin_libs / "kotlin-stdlib-2.0.21.jar"
    run("java", "-cp", args.kotlin_libs / "*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-Xskip-metadata-version-check", "-Xfriend-paths=" + ",".join(map(str, jars)),
        "-module-name", "DraBornTranslate_app_release", "-jvm-target", "1.8", "-classpath",
        os.pathsep.join(map(str, [stdlib, args.android_jar, *jars])), "-d", classes,
        SOURCE / "GameTranslatorEngine.kt", SOURCE / "TozTranslationModel.kt", *sorted((SOURCE / "liveaudio").glob("*.kt")))
    payload = work / "overlay.jar"
    with ZipFile(payload, "w", compression=ZIP_DEFLATED) as jar:
        for entry in sorted(classes.rglob("*.class")):
            jar.write(entry, entry.relative_to(classes).as_posix())
    new = work / "new"
    new.mkdir()
    run(args.android_tools / "d8", "--release", "--min-api", "29", "--lib", args.android_jar,
        *(value for jar in jars for value in ("--classpath", jar)), "--output", new, payload)
    run("javac", "-cp", args.dexlib, "-d", work, HERE / "OverlayDex.java")
    command = ("java", "-cp", os.pathsep.join([str(work), args.dexlib]), "OverlayDex")
    run(*command, "filter", baseline, overlay)
    index = 2
    for dex in sorted(new.glob("classes*.dex")):
        while (overlay / f"classes{index}.dex").exists():
            index += 1
        shutil.move(dex, overlay / f"classes{index}.dex")
    run(*command, "verify", baseline, overlay)
    return overlay


def punctuation_assets(archive, work, overlay):
    spec = json.loads((HERE.parent / "v0.7.20/punctuation.json").read_text())
    if archive is None:
        archive = work / "punct-en.tar.bz2"
        with urlopen(spec["url"], timeout=120) as stream, archive.open("wb") as out:
            shutil.copyfileobj(stream, out)
    with archive.open("rb") as stream:
        if file_digest(stream, "sha256").hexdigest() != spec["sha256"]:
            raise ValueError("English punctuation archive failed its SHA-256 check")
    assets = "assets/live-audio/"
    (overlay / assets).mkdir(parents=True)
    additions = {}
    with tarfile.open(archive, "r:bz2") as model:
        for member, details in spec["members"].items():
            matches = [entry for entry in model if entry.isfile() and Path(entry.name).name == member]
            if len(matches) != 1:
                raise ValueError(f"Unexpected punctuation model file: {member}")
            path = assets + details["asset"]
            with model.extractfile(matches[0]) as src, (overlay / path).open("wb") as out:
                shutil.copyfileobj(src, out)
            additions[path] = details["sha256"]
    notice = assets + "PUNCTUATION-NOTICE"
    shutil.copyfile(HERE.parents[1] / "app/src/main" / notice, overlay / notice)
    with (overlay / notice).open("rb") as stream:
        additions[notice] = file_digest(stream, "sha256").hexdigest()
    return additions


def moonshine_assets(args, work, overlay):
    if args.live_mt_native is None:
        raise ValueError("Supply the Android arm64 libdraborn_live_mt.so for this release")
    spec = json.loads((HERE.parent / "v0.7.21/moonshine.json").read_text())
    assets = "assets/live-audio/"
    additions = {}
    for filename, model in spec.items():
        archive = (args.moonshine_archives or work) / filename
        if not archive.is_file():
            with urlopen(model["url"], timeout=120) as stream, archive.open("wb") as output:
                shutil.copyfileobj(stream, output)
        with archive.open("rb") as stream:
            if file_digest(stream, "sha256").hexdigest() != model["sha256"]:
                raise ValueError(f"Unexpected archive checksum: {filename}")
        models = {entry["name"]: entry for entry in model["files"]}
        destination = overlay / assets / model["id"]
        destination.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive, "r|bz2") as bundle:
            for entry in bundle:
                name = Path(entry.name).name
                if not entry.isfile() or name not in models:
                    continue
                with bundle.extractfile(entry) as source, (destination / name).open("wb") as output:
                    shutil.copyfileobj(source, output)
        for name, details in models.items():
            path = assets + model["id"] + "/" + name
            additions[path] = details["sha256"]
    files = {assets + name: HERE.parents[1] / "app/src/main" / assets / name for name in
             ("models.json", "LIVE-MODELS-NOTICE", "HY-MT2-LICENSE", "LLAMA-CPP-LICENSE")}
    files["lib/arm64-v8a/libdraborn_live_mt.so"] = args.live_mt_native
    for name, source in files.items():
        destination = overlay / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
        with destination.open("rb") as stream:
            additions[name] = file_digest(stream, "sha256").hexdigest()
    return additions


def assemble(base, output, overlay, target, additions):
    manifest = "AndroidManifest.xml"
    old_version, old_code, _ = VERSIONS[target]
    with ZipFile(base) as original:
        removals = [name for name in original.namelist() if SIGNATURE.fullmatch(name) or name in additions]
        changed = [manifest]
        (overlay / manifest).write_bytes(manifest_version(original.read(manifest), old_version, target, old_code, old_code + 1))
        removals.extend(name for name in original.namelist() if DEX.fullmatch(name) and not (overlay / name).is_file())
        for dex in sorted(overlay.glob("classes*.dex")):
            if dex.name not in original.namelist():
                changed.append(dex.name)
            elif dex.read_bytes() != original.read(dex.name):
                removals.append(dex.name)
                changed.append(dex.name)
    # Preserve the compressed byte ranges of resources and models from the published APK.
    shutil.copyfile(base, output)
    run("zip", "-q", "-d", output, manifest, *removals)
    run("zip", "-q", "-X", "-4", output, *changed, cwd=overlay)
    if additions:
        if target == "0.7.21":
            native = [name for name in additions if name.startswith("lib/")]
            models = [name for name in additions if not name.startswith("lib/")]
            run("zip", "-q", "-X", "-4", output, *models, cwd=overlay)
            run("zip", "-q", "-X", "-0", output, *native, cwd=overlay)
        else:
            run("zip", "-q", "-X", "-0", output, *additions, cwd=overlay)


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


def check(base, result, tools, target, additions):
    run(tools / "zipalign", "-c", "-P", 16, "4", result)
    code = VERSIONS[target][1] + 1
    metadata = f"name='com.draborneagle.draborntranslate.v5' versionCode='{code}' versionName='{target}'"
    if metadata not in run(tools / "aapt", "dump", "badging", result, capture=True):
        raise ValueError("Incorrect app version or package")
    manifest = run(tools / "aapt", "dump", "xmltree", result, "AndroidManifest.xml", capture=True)
    for field in ("android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                  ".liveaudio.LiveAudioActivity", ".liveaudio.LiveAudioService"):
        if field not in manifest:
            raise ValueError(f"Missing manifest declaration: {field}")
    with ZipFile(base) as original, ZipFile(result) as apk:
        if apk.testzip() is not None or len(apk.namelist()) != len(set(apk.namelist())):
            raise ValueError("The ZIP structure is invalid")
        for info in original.infolist():
            name = info.filename
            if not (SIGNATURE.fullmatch(name) or DEX.fullmatch(name) or name == "AndroidManifest.xml" or name in additions):
                if apk.getinfo(name).CRC != info.CRC:
                    raise ValueError(f"Unexpected change to {name}")
        for name, expected in additions.items():
            with apk.open(name) as content:
                if file_digest(content, "sha256").hexdigest() != expected:
                    raise ValueError(f"Unexpected packaged model file: {name}")
        if any(name.endswith((".jks", ".keystore", ".p12")) or "imza-parolasi" in name for name in apk.namelist()):
            raise ValueError("Private signing material in APK")


def main(args):
    with args.base.open("rb") as baseline:
        if file_digest(baseline, "sha256").hexdigest() != VERSIONS[args.target][2]:
            raise ValueError("Unexpected baseline APK SHA-256")
    verify_signature(args.base, args.android_tools)
    with tempfile.TemporaryDirectory(prefix="draborn-0719-") as directory:
        work = Path(directory)
        plain, aligned, signed = (work / name for name in ("plain.apk", "aligned.apk", "signed.apk"))
        overlay = compile_overlay(args, work)
        additions = {}
        if args.target == "0.7.20":
            additions = punctuation_assets(args.punctuation_archive, work, overlay)
        elif args.target == "0.7.21":
            additions = moonshine_assets(args, work, overlay)
        assemble(args.base, plain, overlay, args.target, additions)
        run(args.android_tools / "zipalign", "-f", "-P", 16, "4", plain, aligned)
        output = aligned
        if args.keystore_zip:
            sign(args.keystore_zip, aligned, signed, args.android_tools, work)
            output = signed
        check(args.base, output, args.android_tools, args.target, additions)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(output, args.output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("base", "output"):
        parser.add_argument(name, type=Path)
    for name in ("android-tools", "android-jar", "kotlin-libs", "dex2jar"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--dexlib", required=True, help="Dexlib2 2.5.2 with Guava and JSR305 on the classpath")
    parser.add_argument("--keystore-zip", type=Path)
    parser.add_argument("--target", choices=VERSIONS, default="0.7.19")
    parser.add_argument("--punctuation-archive", type=Path)
    parser.add_argument("--moonshine-archives", type=Path)
    parser.add_argument("--live-mt-native", type=Path)
    main(parser.parse_args())
