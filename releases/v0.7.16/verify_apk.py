"""Check compatibility with v0.7.13 and run the timeline checks using the shipped DEX."""
import argparse
from hashlib import sha256
from pathlib import Path
import tempfile
from zipfile import ZipFile

from build_apk import CERTIFICATE, HERE, PACK_SHA, MODEL_SHA, command


def digest(package, name):
    with package.open(name) as stream:
        state = sha256()
        while block := stream.read(256 * 1024):
            state.update(block)
        return state.hexdigest()


def verify(apk, base, android_jar, tools, stdlib, dex2jar, json_jar):
    certificate = command(tools / "apksigner", "verify", "--print-certs", apk, capture=True)
    assert f"SHA-256 digest: {CERTIFICATE}" in certificate
    command(tools / "zipalign", "-c", "-P", 16, 4, apk)
    with ZipFile(apk) as updated, ZipFile(base) as previous, tempfile.TemporaryDirectory(prefix="capture-check-") as temp:
        out = Path(temp)
        assert updated.testzip() is None
        assert digest(updated, "assets/capture-asr/ggml-base.en-q5_1.bin") == MODEL_SHA
        assert digest(updated, "assets/capture-asr/gta-6-tr.gz") == PACK_SHA
        for entry in previous.infolist():
            if entry.filename == "lib/arm64-v8a/libdraborn_whisper.so":
                continue
            if entry.filename.startswith(("assets/", "lib/")) or entry.filename in {"classes2.dex", "classes3.dex",
                    "classes4.dex", "classes5.dex", "resources.arsc"}:
                assert updated.getinfo(entry.filename).CRC == entry.CRC, entry.filename
        jars = []
        for name in ("classes.dex", "classes2.dex", "classes6.dex"):
            dex = Path(updated.extract(name, out))
            jar = dex.with_suffix(".jar")
            command(dex2jar, "-f", "-o", jar, dex)
            jars.append(jar)
        cp = ":".join(map(str, (stdlib, json_jar, android_jar, *jars)))
        command("javac", "-encoding", "UTF-8", "-cp", cp, "-d", out, HERE / "CheckCaptures.java")
        command("java", "-Xverify:none", "-cp", f"{out}:{cp}", "com.draborneagle.draborntranslate.CheckCaptures")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "base"):
        cli.add_argument(name, type=Path)
    for name in ("android-jar", "tools", "stdlib", "dex2jar", "json-jar"):
        cli.add_argument("--" + name, type=Path, required=True)
    verify(**vars(cli.parse_args()))
