"""Build the v0.7.17 capture update from the published v0.7.16 APK."""
import argparse
from hashlib import file_digest
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

from manifest import manifest_version

HERE = Path(__file__).resolve().parent
SRC = HERE.parents[1] / "app/src/main/java/com/draborneagle/draborntranslate"
BASE_SHA = "353eaab2b9afd34d6dc6c0c0f98ea52e479f92f58064d2eb50fa0166011a87e5"
MODEL_SHA = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"
PACK_SHA = "f64f4505e9d41246c86ba1ac87f0932bc102d01d820acb4abdaff61f0b21a268"
CERTIFICATE = "2a1caa144d305716f2b60238ddf9cd0114843adf765cf71c829daa7cad3618d5"
PACKAGE = "com.draborneagle.draborntranslate.v5"
NS = "com/draborneagle/draborntranslate/"


def command(*args, capture=False):
    return subprocess.run([str(arg) for arg in args], check=True, text=True, capture_output=capture).stdout


def require_hash(path, expected):
    with path.open("rb") as handle:
        if file_digest(handle, "sha256").hexdigest() != expected:
            raise ValueError(f"Unexpected input checksum: {path.name}")


def verify_signature(path, tools):
    if f"certificate SHA-256 digest: {CERTIFICATE}" not in command(tools / "apksigner",
            "verify", "--print-certs", path, capture=True):
        raise ValueError("Unexpected DraBornTranslate signing certificate")


def build_dex(work, base, tools, android_jar, kotlin_libs, dex2jar, sources):
    with ZipFile(base) as apk:
        files = [info for info in apk.infolist() if re.fullmatch(r"classes[2-6]?\.dex", info.filename)]
        dex_paths = [Path(apk.extract(info, work)) for info in sorted(files, key=lambda info: info.filename)]
    if len(dex_paths) != 6:
        raise ValueError("Unexpected base APK DEX inventory")
    jars = []
    for dex in dex_paths:
        jar = dex.with_suffix(".jar")
        command(dex2jar, "-f", "-o", jar, dex)
        jars.append(jar)
    stdlib = kotlin_libs / "kotlin-stdlib-2.0.21.jar"
    if not stdlib.is_file():
        raise ValueError("Kotlin 2.0.21 compiler libraries are required")
    classpath = ":".join(map(str, (stdlib, android_jar, *jars)))
    compiled = work / "kotlin"
    command("java", "-cp", kotlin_libs / "*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-Xskip-metadata-version-check",
            "-Xfriend-paths=" + ",".join(map(str, jars)), "-module-name", "app",
            "-jvm-target", "1.8", "-classpath", classpath, "-d", compiled,
            *sorted((HERE / "compile-stubs").glob("*.kt")), sources / "CaptureInbox.kt",
            sources / "CaptureInboxActivity.kt", sources / "CaptureMediaDeletion.kt",
            sources / "FocusTranslation.kt", sources / "FocusOcr.kt",
            *sorted(sources.glob("CaptureClip*.kt")))
    additions = work / "captures.jar"
    with ZipFile(additions, "w", compression=ZIP_DEFLATED) as jar:
        for path in sorted((compiled / NS).glob("*.class")):
            owner = path.stem.split("$", 1)[0]
            if owner not in {"AppScreensKt", "CaptionOverlayKt", "FocusRegion", "FocusText", "LiveFocus", "LiveFocusFrames"}:
                jar.write(path, NS + path.name)
    extra = work / "capture-dex"
    extra.mkdir()
    class_args = [arg for jar in jars for arg in ("--classpath", jar)]
    command(tools / "d8", "--release", "--min-api", 29, "--lib", android_jar,
            *class_args, "--output", extra, additions)
    return extra / "classes.dex"


def assemble(base, output, additions):
    with ZipFile(base) as apk, ZipFile(output, "w", compresslevel=4, allowZip64=False) as result:
        for entry in apk.infolist():
            if re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", entry.filename, re.I):
                continue
            if entry.filename == "AndroidManifest.xml":
                content = manifest_version(apk.read(entry), "0.7.16", "0.7.17", 34, 35)
            elif entry.filename == "classes6.dex":
                content = additions.read_bytes()
            else:
                content = apk.read(entry)
            result.writestr(entry, content)


def sign(path, aligned, signed, tools, work):
    with ZipFile(path) as keys:
        key, password = work / "release.jks", work / "password.txt"
        for target in (key, password):
            target.touch(mode=0o600, exist_ok=False)
        key.write_bytes(keys.read("DraBornTranslate-v5-release.jks"))
        password.write_bytes(keys.read("imza-parolasi.txt").strip() + b"\n")
    command(tools / "apksigner", "sign", "--ks", key, "--ks-key-alias", "draborntranslate-v5",
            "--ks-pass", f"file:{password}", "--v4-signing-enabled", "false", "--out", signed, aligned)
    verify_signature(signed, tools)


def build(base, output, android_tools, android_jar, kotlin_libs, dex2jar, keystore_zip, sources):
    require_hash(base, BASE_SHA)
    verify_signature(base, android_tools)
    with tempfile.TemporaryDirectory(prefix="draborn-0717-") as folder:
        work = Path(folder)
        extra = build_dex(work, base, android_tools, android_jar, kotlin_libs, dex2jar, sources)
        plain, aligned, signed = [work / name for name in ("plain.apk", "aligned.apk", "signed.apk")]
        assemble(base, plain, extra)
        command(android_tools / "zipalign", "-f", "-P", 16, 4, plain, aligned)
        target = aligned
        if keystore_zip is not None:
            sign(keystore_zip, aligned, signed, android_tools, work)
            target = signed
        command(android_tools / "zipalign", "-c", "-P", 16, 4, target)
        badging = command(android_tools / "aapt", "dump", "badging", target, capture=True)
        if f"name='{PACKAGE}' versionCode='35' versionName='0.7.17'" not in badging:
            raise ValueError("Unexpected Android package/version")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(target, output)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("base", type=Path)
    cli.add_argument("output", type=Path)
    for flag in ("android-tools", "android-jar", "kotlin-libs", "dex2jar"):
        cli.add_argument("--" + flag, required=True, type=Path)
    cli.add_argument("--sources", type=Path, default=SRC)
    cli.add_argument("--keystore-zip", type=Path)
    build(**vars(cli.parse_args()))
