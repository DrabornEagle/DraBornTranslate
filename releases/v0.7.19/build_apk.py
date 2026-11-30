"""Build and check the v0.7.19 update over the published v0.7.18 binary."""
import argparse
from hashlib import file_digest
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "app/src/main/java/com/draborneagle/draborntranslate"
BASE_SHA = "159607d79351f16ff40f279cb3e29599242fa3106b88d81847ac1216a972eae4"
CERT = "2a1caa144d305716f2b60238ddf9cd0114843adf765cf71c829daa7cad3618d5"
METADATA = "name='com.draborneagle.draborntranslate.v5' versionCode='37' versionName='0.7.19'"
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
    for index, dex in enumerate(sorted(new.glob("classes*.dex")), len(originals) + 1):
        shutil.move(dex, overlay / f"classes{index}.dex")
    run(*command, "verify", baseline, overlay)
    return overlay


def assemble(base, output, overlay):
    manifest = "AndroidManifest.xml"
    with ZipFile(base) as original:
        removals = [name for name in original.namelist() if SIGNATURE.fullmatch(name)]
        changed = [manifest]
        (overlay / manifest).write_bytes(manifest_version(original.read(manifest), "0.7.18", "0.7.19", 36, 37))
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


def check(base, result, tools):
    run(tools / "zipalign", "-c", "-P", 16, "4", result)
    if METADATA not in run(tools / "aapt", "dump", "badging", result, capture=True):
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
            if not (SIGNATURE.fullmatch(name) or DEX.fullmatch(name) or name == "AndroidManifest.xml"):
                if apk.getinfo(name).CRC != info.CRC:
                    raise ValueError(f"Unexpected change to {name}")
        if any(name.endswith((".jks", ".keystore", ".p12")) or "imza-parolasi" in name for name in apk.namelist()):
            raise ValueError("Private signing material in APK")


def main(args):
    with args.base.open("rb") as baseline:
        if file_digest(baseline, "sha256").hexdigest() != BASE_SHA:
            raise ValueError("Unexpected baseline APK SHA-256")
    verify_signature(args.base, args.android_tools)
    with tempfile.TemporaryDirectory(prefix="draborn-0719-") as directory:
        work = Path(directory)
        plain, aligned, signed = (work / name for name in ("plain.apk", "aligned.apk", "signed.apk"))
        overlay = compile_overlay(args, work)
        assemble(args.base, plain, overlay)
        run(args.android_tools / "zipalign", "-f", "-P", 16, "4", plain, aligned)
        output = aligned
        if args.keystore_zip:
            sign(args.keystore_zip, aligned, signed, args.android_tools, work)
            output = signed
        check(args.base, output, args.android_tools)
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
    main(parser.parse_args())
