"""Restore the original-key signed APK from its verified release bytes and public input files."""
from hashlib import file_digest
from io import BytesIO
import json, pathlib, sys, tarfile
from zipfile import ZipFile

here=pathlib.Path(__file__).resolve().parent
base,archive,apk=map(pathlib.Path,sys.argv[1:])
recipe=json.loads((here/"recipe.json").read_text())
spec=json.loads(pathlib.Path("releases/v0.7.20/punctuation.json").read_text())

def checksum(path):
    with path.open("rb") as f:
        return file_digest(f,"sha256").hexdigest()
assert checksum(base)==recipe["baseSha256"]
assert checksum(archive)==spec["sha256"]
sources={"payload":BytesIO(b"".join(path.read_bytes() for path in sorted(here.glob("chunk-*"))))}
with tarfile.open(archive,"r:bz2") as models:
    for row in models:
        name=pathlib.Path(row.name).name
        if row.isfile() and name in spec["members"]:
            raw=models.extractfile(row).read()
            verified=BytesIO(raw)
            assert file_digest(verified,"sha256").hexdigest()==spec["members"][name]["sha256"]
            sources[name]=BytesIO(raw)
with base.open("rb") as original, apk.open("wb") as output:
    sources["base"]=original
    for label,offset,remaining in recipe["parts"]:
        reader=sources[label]
        reader.seek(offset)
        while remaining:
            fragment=reader.read(min(remaining,256*1024))
            if not fragment:raise EOFError(label)
            output.write(fragment)
            remaining-=len(fragment)
assert checksum(apk)==recipe["apkSha256"]
with ZipFile(apk) as package:
    assert not any(n.endswith((".keystore",".jks",".p12")) or "imza-parolasi" in n for n in package.namelist())
    (apk.parent/"gta-spoken-index.bin.gz").write_bytes(package.read("assets/live-audio/gta-spoken-index.bin.gz"))
print("Verified APK SHA-256",recipe["apkSha256"])
