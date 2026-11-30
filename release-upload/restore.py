"""Reassemble the verified signed APK using pinned model files and the previous release."""
from hashlib import file_digest
from io import BytesIO
import gzip
import json
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
from urllib.request import urlopen
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
SPEC = Path("releases/v0.7.21/moonshine.json")


def sha256(path):
    with path.open("rb") as stream:
        return file_digest(stream, "sha256").hexdigest()


def data_offset(stream, header):
    stream.seek(header + 26)
    name, extra = struct.unpack("<HH", stream.read(4))
    return header + 30 + name + extra


def model_zip(dest, archives):
    models = json.loads(SPEC.read_text())
    with tempfile.TemporaryDirectory(dir=dest.parent) as working:
        temporary = Path(working)
        paths = []
        for filename, model in models.items():
            source = archives / filename
            if not source.exists():
                with urlopen(model["url"], timeout=120) as remote, source.open("wb") as output:
                    shutil.copyfileobj(remote, output)
            if sha256(source) != model["sha256"]:
                raise ValueError(f"Unexpected model archive: {filename}")
            expected = {file["name"]: file["sha256"] for file in model["files"]}
            prefix = Path("assets/live-audio") / model["id"]
            (temporary / prefix).mkdir(parents=True)
            with tarfile.open(source, "r|bz2") as tar:
                for member in tar:
                    name = Path(member.name).name
                    if not member.isfile() or name not in expected:
                        continue
                    with tar.extractfile(member) as content, (temporary / prefix / name).open("wb") as output:
                        shutil.copyfileobj(content, output)
            for name, digest in expected.items():
                local = prefix / name
                if sha256(temporary / local) != digest:
                    raise ValueError(f"Unexpected model member: {local}")
                paths.append(local)
        subprocess.run(["zip", "-q", "-X", "-4", dest, *paths], check=True, cwd=temporary)


def restore(base, archives, result):
    recipe = json.loads((HERE / "recipe.json").read_text())
    if sha256(base) != recipe["baseSha256"]:
        raise ValueError("Baseline APK SHA-256 mismatch")
    chunks = b"".join(path.read_bytes() for path in sorted(HERE.glob("chunk-*")))
    with tempfile.TemporaryDirectory(dir=result.parent) as working:
        weights = Path(working) / "weights.zip"
        model_zip(weights, archives)
        with base.open("rb") as original, weights.open("rb") as models, result.open("wb") as output:
            sources = {"payload": BytesIO(gzip.decompress(chunks)), "base": original, "models": models}
            for label, offset, remaining in recipe["parts"]:
                reader = sources[label]
                reader.seek(offset)
                while remaining:
                    fragment = reader.read(min(remaining, 1 << 20))
                    if not fragment:
                        raise EOFError(label)
                    output.write(fragment)
                    remaining -= len(fragment)
    if sha256(result) != recipe["apkSha256"]:
        raise ValueError("APK SHA-256 mismatch")
    with ZipFile(result) as package:
        if any(n.endswith((".keystore", ".jks", ".p12")) or "imza-parolasi" in n for n in package.namelist()):
            raise ValueError("Signing material in distribution APK")
        (result.parent / "gta-spoken-index.bin.gz").write_bytes(package.read("assets/live-audio/gta-spoken-index.bin.gz"))
    print("Verified APK SHA-256", recipe["apkSha256"])


if __name__ == "__main__":
    restore(*map(lambda s: Path(s).resolve(), sys.argv[1:]))
