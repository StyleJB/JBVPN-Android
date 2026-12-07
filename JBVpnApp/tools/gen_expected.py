#!/usr/bin/env python3
"""Генератор app/src/main/cpp/jbg_expected.h.

Значения, которые нельзя менять без пересборки:
  --dex   sha256 файла classes.dex из готового APK (после первой сборки)
  --cert  sha256 сертификата подписи (apksigner --print-certs)
  --key   32-байтный ключ HMAC в hex (тот же лежит на сервере как attest.key)

Ключ не пишется в .so открытым текстом: он разбит на два куска, каждый
заксорен своей половиной маски, собирается в рантайме.
"""
import argparse
import pathlib
import secrets

HERE = pathlib.Path(__file__).resolve().parent.parent
OUT = HERE / "app/src/main/cpp/jbg_expected.h"

TEMPLATE = """/* СГЕНЕРИРОВАНО tools/gen_expected.py — руками не править. */
#ifndef JBG_EXPECTED_H
#define JBG_EXPECTED_H

/* sha256(classes.dex) */
#define JBG_EXPECTED_DEX "{dex}"

/* sha256(DER сертификата подписи) */
#define JBG_EXPECTED_CERT "{cert}"

/* Ключ HMAC: две половины, каждая заксорена своей половиной маски. */
#define JBG_KEY_A   {{ {a} }}
#define JBG_KEY_B   {{ {b} }}
#define JBG_KEY_MASK {{ {m} }}

#endif
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dex", default="00" * 32)
    ap.add_argument("--cert", default="00" * 32)
    ap.add_argument("--key", default="")
    args = ap.parse_args()

    key = bytes.fromhex(args.key) if args.key else secrets.token_bytes(32)
    mask = secrets.token_bytes(32)
    a = bytes(x ^ y for x, y in zip(key[:16], mask[:16]))
    b = bytes(x ^ y for x, y in zip(key[16:], mask[16:]))

    def c(bts):
        return ", ".join("0x%02x" % v for v in bts)

    OUT.write_text(TEMPLATE.format(dex=args.dex, cert=args.cert, a=c(a), b=c(b), m=c(mask)))
    print(f"written {OUT}")
    print("KEY=" + key.hex())


if __name__ == "__main__":
    main()
