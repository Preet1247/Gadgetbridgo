import hmac, hashlib
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESCCM
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

auth_key = bytes.fromhex("0123456789abcdef0123456789abcdef")
phone_nonce = bytes(range(0x10, 0x20))
watch_nonce = bytes(range(0xa0, 0xb0))

# GB literal algorithm (XiaomiAuthService.computeAuthStep3Hmac)
k = hmac.new(phone_nonce + watch_nonce, auth_key, hashlib.sha256).digest()
out = b""; tmp = b""; b = 1
while len(out) < 64:
    tmp = hmac.new(k, tmp + b"miwear-auth" + bytes([b]), hashlib.sha256).digest()
    out += tmp; b += 1
out = out[:64]
# Standard HKDF
std = HKDF(algorithm=hashes.SHA256(), length=64, salt=phone_nonce + watch_nonce, info=b"miwear-auth").derive(auth_key)
assert out == std, "GB derivation is not HKDF?!"
dec_key, enc_key, dec_nonce, enc_nonce = out[0:16], out[16:32], out[32:36], out[36:40]
print("derived", out.hex())
watch_hmac = hmac.new(dec_key, watch_nonce + phone_nonce, hashlib.sha256).digest()
print("watch_hmac", watch_hmac.hex())
enc_nonces = hmac.new(enc_key, phone_nonce + watch_nonce, hashlib.sha256).digest()
print("enc_nonces", enc_nonces.hex())

pt = b"WearBridge CCM test payload \x00\x01\x02"
nonce = enc_nonce + (0).to_bytes(4, "little") + (7).to_bytes(4, "little")
ct = AESCCM(enc_key, tag_length=4).encrypt(nonce, pt, None)
print("ccm_nonce", nonce.hex()); print("ccm_ct", ct.hex())
pt_empty = b""
print("ccm_ct_empty", AESCCM(enc_key, tag_length=4).encrypt(nonce, pt_empty, None).hex())
long_pt = bytes((i * 7) & 0xff for i in range(100))
print("ccm_ct_long", AESCCM(enc_key, tag_length=4).encrypt(nonce, long_pt, None).hex())

ctr = Cipher(algorithms.AES(enc_key), modes.CTR(enc_key)).encryptor()
print("ctr_ct", (ctr.update(pt) + ctr.finalize()).hex())

def gb_crc(payload):
    crc = 0
    for bt in payload:
        for j in range(8):
            crc = (crc << 1) & 0xffffffff
            if (((crc >> 16) & 1) ^ ((bt >> j) & 1)) == 1:
                crc ^= 0x8005
    rev = int('{:032b}'.format(crc)[::-1], 2)
    return rev >> 16
def arc(data):
    crc = 0
    for bt in data:
        crc ^= bt
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc
import random
random.seed(1)
for n in range(200):
    d = bytes(random.randrange(256) for _ in range(random.randrange(0, 300)))
    assert gb_crc(d) == arc(d)
print("crc_check gb==arc for 200 random payloads; crc(123456789)=", hex(gb_crc(b"123456789")))
print("crc_pt", hex(gb_crc(pt)))
