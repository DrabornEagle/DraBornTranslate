"""Restore the locally signed release using verified public runtime files and patch data."""
import argparse
import contextlib
from hashlib import file_digest
import io
import json
from pathlib import Path
import shutil
import tarfile
import urllib.request
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
REGISTRY = Path("releases/v0.7.18/runtime.json")
APK_NAME = "DraBornTranslate-v0.7.18-Android-arm64.apk"


def checksum(path):
    with path.open("rb") as data:
        return file_digest(data, "sha256").hexdigest()


def ready(name, directory, registry):
    target = directory / name
    if not target.is_file():
        request = urllib.request.Request(registry[name]["url"], headers={"User-Agent":"DraBornTranslate-release/0.7.18"})
        with urllib.request.urlopen(request, timeout=180) as source, target.open("wb") as output:
            shutil.copyfileobj(source, output, 128 * 1024)
    if checksum(target) != registry[name]["sha256"]:
        raise ValueError("Public release input checksum mismatch: " + name)
    return target


def main(cache, output, registry_path):
    cache.mkdir(parents=True, exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)
    registry = json.loads(registry_path.read_text())
    recipe = json.loads((HERE / "recipe.json").read_text())
    fragments = sorted(HERE.glob("chunk-*"))
    if not fragments:
        raise ValueError("Release payload fragments are missing")
    with contextlib.ExitStack() as resources:
        base = resources.enter_context(ready("base.apk", cache, registry).open("rb"))
        aar = resources.enter_context(ZipFile(ready("sherpa.aar", cache, registry)))
        ced = resources.enter_context(tarfile.open(ready("ced.tar.bz2", cache, registry)))
        payload = io.BytesIO(b"".join(fragment.read_bytes() for fragment in fragments))
        sources = {
            "base": base,
            "payload": payload,
            "sherpa": io.BytesIO(aar.read("jni/arm64-v8a/libsherpa-onnx-jni.so")),
            "silero": resources.enter_context(ready("silero_vad.onnx", cache, registry).open("rb")),
            "gtcrn": resources.enter_context(ready("gtcrn_simple.onnx", cache, registry).open("rb")),
            "ced": io.BytesIO(ced.extractfile("sherpa-onnx-ced-tiny-audio-tagging-2024-04-19/model.int8.onnx").read()),
        }
        apk = output / APK_NAME
        with apk.open("wb") as result:
            for label, offset, length in recipe["parts"]:
                source = sources[label]
                source.seek(offset)
                while length:
                    block = source.read(min(length, 256 * 1024))
                    if not block:
                        raise EOFError("Truncated release input: " + label)
                    result.write(block)
                    length -= len(block)
        if checksum(apk) != recipe["apkSha256"]:
            raise ValueError("The reconstructed APK differs from the signed release")
        with ZipFile(apk) as packaged:
            (output / "gta-spoken-index.bin.gz").write_bytes(packaged.read("assets/live-audio/gta-spoken-index.bin.gz"))
    print("Verified release SHA-256:", recipe["apkSha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--registry", type=Path, default=REGISTRY)
    main(**{k if k != "registry" else "registry_path": v for k,v in vars(parser.parse_args()).items()})
