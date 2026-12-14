"""Independent test vectors for the WearBridge Zepp OS (Huami 2021) code.

Nothing here comes from Gadgetbridge code. The protocol layout follows the WearBridge notes
(docs/research/OTHER_PROTOCOLS.md §2.4-2.5, which cite GB); the arithmetic comes from:
  * OpenSSL 3 (sect163r2 = NIST B-163) for every elliptic-curve value, through the command line;
  * the Python `cryptography` package for AES-128-ECB and `zlib.crc32` for CRC-32.

Run:  python3 -I docs/research/vectors/zeppos_gen.py > device/zeppos/src/test/resources/zeppos_vectors.txt
Output: one `name hex` pair per line; `#` lines are comments. The private keys are throw-away
test values generated here, not keys of any device.

Encoding used by the protocol: a field element or scalar is 24 bytes little-endian (six
little-endian 32-bit words); a public key is x || y (48 bytes). OpenSSL uses 21-byte big-endian.
"""
import hashlib
import os
import subprocess
import tempfile
import zlib

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

OID_SECT163R2 = bytes.fromhex("06052b8104000f")
OID_EC_PUBLIC_KEY = bytes.fromhex("06072a8648ce3d0201")


def der(tag, content):
    assert len(content) < 128
    return bytes([tag, len(content)]) + content


def private_key_der(scalar_be21):
    # ECPrivateKey { version 1, privateKey, [0] parameters } without the optional public key:
    # OpenSSL computes the public point itself.
    return der(0x30, der(0x02, b"\x01") + der(0x04, scalar_be21) + der(0xA0, OID_SECT163R2))


def public_key_der(x_be21, y_be21):
    alg = der(0x30, OID_EC_PUBLIC_KEY + OID_SECT163R2)
    return der(0x30, alg + der(0x03, b"\x00\x04" + x_be21 + y_be21))


def openssl(*args, data=None):
    return subprocess.run(["openssl", *args], input=data, capture_output=True, check=True).stdout


def le24(be21):
    assert len(be21) == 21
    return be21[::-1] + b"\x00\x00\x00"


def from_le24(le):
    assert len(le) == 24 and le[21:] == b"\x00\x00\x00"
    return le[:21][::-1]


def public_point(scalar_be21):
    with tempfile.TemporaryDirectory() as d:
        k = os.path.join(d, "k.der")
        open(k, "wb").write(private_key_der(scalar_be21))
        spki = openssl("ec", "-inform", "DER", "-in", k, "-pubout", "-outform", "DER")
    point = spki[-43:]
    assert point[0] == 4
    return point[1:22], point[22:43]


def shared_x(scalar_be21, peer_x_be21, peer_y_be21):
    with tempfile.TemporaryDirectory() as d:
        k = os.path.join(d, "k.der")
        p = os.path.join(d, "p.der")
        open(k, "wb").write(private_key_der(scalar_be21))
        open(p, "wb").write(public_key_der(peer_x_be21, peer_y_be21))
        # pkeyutl rejects a peer point that is not on the curve, so this also validates it.
        out = openssl("pkeyutl", "-derive", "-keyform", "DER", "-inkey", k, "-peerform", "DER", "-peerkey", p)
    assert len(out) == 21
    return out


def scalar(seed):
    # 162-bit scalars (below the group order), as WearBridge generates them.
    v = int.from_bytes(seed, "big") & ((1 << 162) - 1)
    assert v > 0
    return v.to_bytes(21, "big")


def aes_ecb(key, data):
    e = Cipher(algorithms.AES(key), modes.ECB()).encryptor()
    return e.update(data) + e.finalize()


def out(name, value):
    print(f"{name} {value.hex()}")


print("# B-163 key pairs and shared x from OpenSSL", openssl("version").decode().strip())
for i in range(4):
    a = scalar(hashlib.sha256(f"wearbridge zeppos a{i}".encode()).digest()[:21])
    b = scalar(hashlib.sha256(f"wearbridge zeppos b{i}".encode()).digest()[:21])
    ax, ay = public_point(a)
    bx, by = public_point(b)
    s = shared_x(a, bx, by)
    assert s == shared_x(b, ax, ay)
    out(f"ecdh{i}.a", le24(a))
    out(f"ecdh{i}.a_pub", le24(ax) + le24(ay))
    out(f"ecdh{i}.b", le24(b))
    out(f"ecdh{i}.b_pub", le24(bx) + le24(by))
    out(f"ecdh{i}.shared_x", le24(s))

# The device public key in GB's testAuth() (InitOperation2021.java:77). OpenSSL accepting it as a
# sect163r2 point confirms the curve and the little-endian x||y layout from a second source.
gb_device_pub = bytes.fromhex(
    "e6016aba1de7ac0f0c7f0ff7e2243e6662b5e03b01000000"
    "ad8a4bedc76a1efde7725cc662b54835513e3d5705000000"
)
dx, dy = from_le24(gb_device_pub[:24]), from_le24(gb_device_pub[24:])
phone = scalar(bytes.fromhex("5a" * 21))
phone_x, phone_y = public_point(phone)
shared = le24(shared_x(phone, dx, dy))
print("# GB testAuth() device key, accepted by OpenSSL as a sect163r2 point")
out("gbdevice.pub", gb_device_pub)
out("gbdevice.phone", le24(phone))
out("gbdevice.phone_pub", le24(phone_x) + le24(phone_y))
out("gbdevice.shared_x", shared)

# 2021 authentication with the vector above (OTHER_PROTOCOLS.md §2.4):
#   session key = shared[8..24) XOR auth key; sequence = LE u32 of shared[0..4);
#   proof = 05 || AES-ECB(random, auth key) || AES-ECB(random, session key).
auth_key = bytes.fromhex("00112233445566778899aabbccddeeff")
device_random = bytes(range(0x40, 0x50))
session = bytes(a ^ b for a, b in zip(shared[8:24], auth_key))
sequence = int.from_bytes(shared[0:4], "little")
print("# 2021 authentication")
out("auth.key", auth_key)
out("auth.device_response", bytes([0x10, 0x04, 0x01]) + device_random + gb_device_pub)
out("auth.phone_pubkey_command", bytes([0x04, 0x02, 0x00, 0x02]) + le24(phone_x) + le24(phone_y))
out("auth.session_key", session)
out("auth.sequence", sequence.to_bytes(4, "big"))
out("auth.proof", b"\x05" + aes_ecb(auth_key, device_random) + aes_ecb(session, device_random))

# Chunked 2021 encoding (OTHER_PROTOCOLS.md §2.5), extended header, MTU 23 (20-byte writes):
# first chunk 03 | flags | 00 | handle | count | length u32 | endpoint u16 | data (9 bytes),
# later chunks 03 | flags | 00 | handle | count | data (15 bytes). Flags: 01 first, 06 last,
# 08 encrypted. Encrypted: data || seq u32 || CRC-32(data || seq) u32, zero-padded to 16,
# AES-ECB with key = session key XOR handle (every byte).
def chunks(endpoint, data, handle, mtu, key=None, seq=None):
    length = len(data)
    flags_enc = 0
    if key is not None:
        body = data + seq.to_bytes(4, "little")
        body += zlib.crc32(body).to_bytes(4, "little")
        body += bytes(-len(body) % 16)
        data = aes_ecb(bytes(k ^ handle for k in key), body)
        flags_enc = 0x08
    result, pos, count = [], 0, 0
    while pos < len(data):
        header = 11 if count == 0 else 5
        n = min(len(data) - pos, mtu - 3 - header)
        flags = flags_enc | (0x01 if count == 0 else 0) | (0x06 if pos + n == len(data) else 0)
        h = bytes([0x03, flags, 0x00, handle, count])
        if count == 0:
            h += length.to_bytes(4, "little") + endpoint.to_bytes(2, "little")
        result.append(h + data[pos:pos + n])
        pos += n
        count += 1
    return result


plain = bytes(range(1, 31))
print("# chunked: plaintext, endpoint 0x0082, handle 1, MTU 23")
out("chunk.plain.data", plain)
for i, c in enumerate(chunks(0x0082, plain, 1, 23)):
    out(f"chunk.plain.{i}", c)
print("# chunked: encrypted with auth.session_key, endpoint 0x0090, handle 0x7f, sequence auth.sequence, MTU 23")
for i, c in enumerate(chunks(0x0090, plain, 0x7F, 23, session, sequence)):
    out(f"chunk.enc.{i}", c)
