#!/usr/bin/env python3
"""Dex-register guard: fail if any app method uses >255 registers.

ART's verifier rejects such methods at launch (VerifyError) while JVM
tests stay green, so this runs in CI on the built APK.
Usage: dex_guard.py <apk> <package-prefix e.g. app/duovisium>
"""
import sys
import zipfile

from loguru import logger
logger.remove()
from androguard.core.dex import DEX  # noqa: E402


def main() -> int:
    apk, prefix = sys.argv[1], sys.argv[2]
    worst = []
    with zipfile.ZipFile(apk) as z:
        dex_names = [n for n in z.namelist() if n.endswith(".dex")]
        for name in dex_names:
            dex = DEX(z.read(name))
            for cls in dex.get_classes():
                if not cls.get_name().startswith("L" + prefix):
                    continue
                for method in cls.get_methods():
                    code = method.get_code()
                    if code is None:
                        continue
                    regs = code.get_registers_size()
                    if regs > 255:
                        worst.append((regs, cls.get_name(), method.get_name()))
    if worst:
        for regs, cls, m in sorted(worst, reverse=True):
            print(f"FAIL {regs} registers: {cls} {m}")
        return 1
    print("dex guard: no app method exceeds 255 registers")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
