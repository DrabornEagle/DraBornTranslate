"""Reassemble the locally signed v0.7.19 APK from public v0.7.18 bytes and release fragments."""
from hashlib import file_digest
from io import BytesIO
import json
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent

def digest(path):
    with path.open("rb") as file:
        return file_digest(file, "sha256").hexdigest()

def recover(base, apk):
    recipe = json.loads((HERE / "recipe.json").read_text())
    assert digest(base) == recipe["baseSha256"], "The baseline failed its integrity check"
    patch = BytesIO(b"".join(p.read_bytes() for p in sorted(HERE.glob("chunk-*"))))
    with base.open("rb") as source, apk.open("wb") as output:
        for label, offset, remaining in recipe["parts"]:
            input_file = {"base": source, "payload": patch}[label]
            input_file.seek(offset)
            while remaining:
                chunk = input_file.read(min(remaining, 256 * 1024))
                if not chunk:
                    raise ValueError("Truncated release fragment")
                output.write(chunk)
                remaining -= len(chunk)
    assert digest(apk) == recipe["apkSha256"], "The restored APK does not match the signed build"
    with ZipFile(apk) as package:
        assert not any(name.endswith((".jks", ".keystore", ".p12")) or "imza-parolasi" in name for name in package.namelist())
        with package.open("assets/live-audio/gta-spoken-index.bin.gz") as stream, (apk.parent / "gta-spoken-index.bin.gz").open("wb") as out:
            shutil.copyfileobj(stream, out)
    print("Verified APK SHA-256", recipe["apkSha256"])

if __name__ == "__main__":
    recover(Path(sys.argv[1]), Path(sys.argv[2]))
