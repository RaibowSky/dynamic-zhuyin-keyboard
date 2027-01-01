"""Repack Bopogram's "lite" character model for the keyboard.

Usage: py tools/build_context_model.py bopogram-charlm-lite-2026.12.1.zip

The zip is on https://github.com/aqua0801/bopogram/releases (model CC BY-SA 4.0).
The weights are unchanged; only the container is, so the app needs no JSON:
big-endian "ZCM1", d, layers, heads, ff, characters, positions, then one UTF-16 unit per
character (0 for the special ids and for characters outside the BMP), then the tensors in
the order of ORDER below.
"""
import hashlib
import json
import struct
import sys
import zipfile
from array import array
from pathlib import Path

SOURCE_SHA256 = "ebf6671c130fcde41abc3302e19cba805bf707e7115c61f33be2041959a211c3"
OUT = Path(__file__).resolve().parent.parent / "app/src/main/assets/context_model.bin"
SPECIALS = ["<pad>", "<x>", "<n>", "<e>", "<p>", "<s>"]
LAYER = ["norm1.w", "norm1.b", "norm2.w", "norm2.b"] + [
    f"{name}.{part}" for name in ("qkv", "proj", "ff1", "ff2") for part in ("q", "scale", "b")]


def main() -> None:
    with zipfile.ZipFile(sys.argv[1]) as pack:
        def read(suffix: str) -> bytes:
            return pack.read(next(n for n in pack.namelist() if n.endswith(suffix)))
        raw = read("charlm-lite.bin")
        chars = json.loads(read("charlm-lite.json"))["chars"]
    if hashlib.sha256(raw).hexdigest() != SOURCE_SHA256:
        raise SystemExit("Not the expected model")
    size, = struct.unpack("<I", raw[8:12])
    head = json.loads(raw[12:12 + size])
    start = (12 + size + 63) // 64 * 64
    assert chars[:6] == SPECIALS and head["ln_eps"] == 1e-5
    tensors = {t["name"]: t for t in head["tensors"]}
    order = ["emb.q", "emb.scale", "out_bias", "pos", "norm.w", "norm.b"] + [
        f"{layer}.{name}" for layer in range(head["n_layers"]) for name in LAYER]
    assert set(order) == set(tensors)
    out = bytearray(b"ZCM1" + struct.pack(">6i", *(head[k] for k in
                    ("d_model", "n_layers", "n_heads", "d_ff", "n_chars", "max_len"))))
    for char in chars:
        out += struct.pack(">H", ord(char) if len(char) == 1 and ord(char) < 0x10000 else 0)
    for name in order:
        tensor = tensors[name]
        count = 1
        for length in tensor["shape"]:
            count *= length
        begin = start + tensor["offset"]
        if tensor["dtype"] == "i8":
            out += raw[begin:begin + count]
        else:
            values = array("f", raw[begin:begin + 4 * count])
            if sys.byteorder == "little":
                values.byteswap()
            out += values.tobytes()
    OUT.write_bytes(out)
    print(OUT, len(out), hashlib.sha256(out).hexdigest())


if __name__ == "__main__":
    main()
