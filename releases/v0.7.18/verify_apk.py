"""Check signing, Android declarations, baseline assets and the packaged live-audio payload."""
import argparse
import collections
import gzip
import json
from pathlib import Path
import re
import struct
from zipfile import ZipFile

from build_apk import DEX_NAMES, PACKAGE, require_digest, run, verify_signature


def verify(base, apk, sdk_tools, speech_index):
    require_digest(base, "base.apk")
    verify_signature(apk, sdk_tools)
    run(sdk_tools / "zipalign", "-c", "-P", 16, 4, apk)
    badging = run(sdk_tools / "aapt", "dump", "badging", apk, capture=True)
    assert f"name='{PACKAGE}' versionCode='36' versionName='0.7.18'" in badging
    assert "sdkVersion:'29'" in badging
    assert "targetSdkVersion:'35'" in badging
    assert "native-code: 'arm64-v8a'" in badging
    manifest = run(sdk_tools / "aapt", "dump", "xmltree", apk, "AndroidManifest.xml", capture=True)
    for name in ("android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                 ".liveaudio.LiveAudioActivity", ".liveaudio.LiveModelsActivity",
                 ".liveaudio.LiveHistoryActivity", ".liveaudio.LiveAudioService"):
        assert name in manifest, name
    microphone = re.search(r'E: service \(line=0\).*?\.liveaudio\.LiveAudioService[^\n]*\n([^\n]*\n){2}', manifest, re.S)
    assert microphone is not None and "0x80" in microphone[0]
    with ZipFile(base) as original, ZipFile(apk) as new:
        assert new.testzip() is None
        counts = collections.Counter(new.namelist())
        assert max(counts.values()) == 1
        modified = set()
        for entry in original.infolist():
            if entry.filename.startswith("META-INF/") and entry.filename.endswith((".MF", ".RSA", ".SF", ".DSA", ".EC")):
                continue
            if new.getinfo(entry.filename).CRC != entry.CRC:
                modified.add(entry.filename)
        assert modified == {"AndroidManifest.xml", "classes.dex"}, modified
        assert new.read("classes.dex").count(b"LiveAudioEntry;") == 1
        classes = [name for name in new.namelist() if DEX_NAMES.fullmatch(name) and name not in original.namelist()]
        assert classes, "No live DEX"
        for needle in (b"LiveAudioActivity", b"LiveAudioService", b"OnlineRecognizer", b"AudioRecord"):
            assert any(needle in new.read(name) for name in classes), needle
        for name in ("silero_vad.onnx", "gtcrn_simple.onnx", "ced-tiny-int8.onnx",
                     "ced-labels.csv", "zipformer-en.vocab", "SHERPA-LICENSE", "ONNX-LICENSE"):
            assert new.getinfo("assets/live-audio/" + name).file_size > 10
        assert not any(name.endswith((".jks", ".keystore", ".p12")) or "imza-parolasi" in name for name in counts)
        native = new.getinfo("lib/arm64-v8a/libsherpa-onnx-jni.so")
        assert native.compress_type == 0
        assert new.read(native)[:4] == b"\x7fELF"
        catalog = json.loads(new.read("assets/live-audio/models.json"))
        assert len(catalog["models"]) == 2
        assert all(file["url"].startswith("https://huggingface.co/") and len(file["sha256"]) == 64
                   for model in catalog["models"] for file in model["files"])
        if speech_index:
            data = gzip.decompress(new.read("assets/live-audio/gta-spoken-index.bin.gz"))
            count = struct.unpack_from(">I", data)[0]
            assert 10_000 <= count <= 150_000
            offset = 4
            keys = set()
            for _ in range(count):
                keys.add(data[offset:offset + 8])
                words = data[offset + 8]
                assert 4 <= words <= 70
                offset += 9 + words * 4
            assert len(keys) == count and offset == len(data)
            print(f"GTA 6 speech index: {count} distinct lines")
    print("ARM64 APK, Android 10+, v0.7.18/36, original signature and base payload verified.")


if __name__ == "__main__":
    arg = argparse.ArgumentParser(description=__doc__)
    for name in ("base", "apk", "sdk_tools"):
        arg.add_argument(name, type=Path)
    arg.add_argument("--speech-index", action="store_true")
    verify(**vars(arg.parse_args()))
