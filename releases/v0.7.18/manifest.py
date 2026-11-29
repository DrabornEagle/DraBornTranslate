"""Extend the published app's binary manifest while retaining all existing Android declarations."""
from pathlib import Path
import importlib.util
import struct

previous = Path(__file__).resolve().parents[1] / "v0.7.17" / "manifest.py"
spec = importlib.util.spec_from_file_location("previous_manifest", previous)
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)

NONE = 0xFFFFFFFF
ANDROID = "http://schemas.android.com/apk/res/android"
JAVA = "com.draborneagle.draborntranslate.liveaudio."


def _pool(chunk, header, values):
    count, styles, flags, start, style_start = struct.unpack_from("<IIIII", chunk, 8)
    if styles or style_start:
        raise ValueError("Unexpected styles in Android manifest strings")
    utf8 = bool(flags & 0x100)
    offsets = [o[0] for o in struct.iter_unpack("<I", chunk[header:header + 4 * count])]
    dec = [base.read_pool_string(chunk, start + offset, utf8) for offset in offsets]
    indices = {text: i for i, (text, _) in reversed(list(enumerate(dec)))}
    last_end = max(end for _, end in dec)
    strings = bytearray(chunk[start:last_end])
    for value in values:
        if value in indices:
            continue
        indices[value] = len(offsets)
        offsets.append(len(strings))
        if utf8:
            encoded = value.encode("utf-8")
            if len(encoded) >= 128 or not value.isascii():
                raise ValueError("Unexpected manifest attribute length")
            strings.extend(bytes([len(value), len(encoded)]) + encoded + b"\0")
        else:
            strings.extend(struct.pack("<H", len(value)) + value.encode("utf-16le") + b"\0\0")
    strings.extend(b"\0" * (-len(strings) % 4))
    index_bytes = struct.pack(f"<{len(offsets)}I", *offsets)
    head = bytearray(chunk[:header])
    struct.pack_into("<IIIII", head, 8, len(offsets), 0, flags & ~1, header + len(index_bytes), 0)
    struct.pack_into("<I", head, 4, header + len(index_bytes) + len(strings))
    return bytes(head) + index_bytes + strings, indices


def extend_manifest(raw):
    raw = base.manifest_version(raw, "0.7.17", "0.7.18", 35, 36)
    permissions = ("android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE_MICROPHONE")
    components = (("activity", JAVA + "LiveAudioActivity"), ("activity", JAVA + "LiveModelsActivity"),
                  ("activity", JAVA + "LiveHistoryActivity"), ("service", JAVA + "LiveAudioService"))
    result = bytearray(raw[:8])
    indices = {}
    resource = {}
    inserted_permissions = inserted_components = 0

    def tag(kind, attrs):
        name = indices[kind]
        namespace = indices[ANDROID]
        encoded = b"".join(
            struct.pack("<IIIHBBI", namespace, resource[attr], value if dtype == 3 else NONE, 8, 0, dtype, value)
            for attr, dtype, value in attrs
        )
        node = struct.pack("<HHIII", 0x0102, 16, 36 + len(encoded), 0, NONE)
        extension = struct.pack("<IIHHHHHH", NONE, name, 20, 20, len(attrs), 0, 0, 0)
        end = struct.pack("<HHIIIII", 0x0103, 16, 24, 0, NONE, NONE, name)
        return node + extension + encoded + end

    for kind, header, chunk in base.chunks(raw, 8):
        if kind == 1:
            chunk, indices = _pool(chunk, header, (*permissions, *(name for _, name in components)))
        elif kind == 0x0180:
            resource = {res: index for index, (res,) in enumerate(struct.iter_unpack("<I", chunk[header:]))}
        elif kind in (0x0102, 0x0103) and struct.unpack_from("<I", chunk, 20)[0] == indices["application"]:
            if kind == 0x0102:
                for permission in permissions:
                    result.extend(tag("uses-permission", [(0x01010003, 3, indices[permission])]))
                    inserted_permissions += 1
            else:
                for element, name in components:
                    attrs = [(0x01010003, 3, indices[name]), (0x01010010, 0x12, 0)]
                    if element == "service":
                        attrs.append((0x01010599, 0x11, 0x80))
                    result.extend(tag(element, attrs))
                    inserted_components += 1
        result.extend(chunk)
    if (inserted_permissions, inserted_components) != (len(permissions), len(components)):
        raise ValueError("Could not add microphone declarations to DraBornTranslate manifest")
    struct.pack_into("<I", result, 4, len(result))
    return bytes(result)
