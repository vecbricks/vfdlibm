#!/usr/bin/env python3
#
# Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License. You may obtain a copy of the
# License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
# is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
# express or implied. See the License for the specific language governing permissions and
# limitations under the License.
"""Writes IntelSinCosTables.java from bionic's s_sin.S and s_cos.S (issue 220).

The data of the two files (reference/bionic-libm-x86_64/, Intel's BSD 3-clause code) is read
here and nowhere else: the 64-entry table of four doubles, the polynomial coefficients, the
reduction constants and the scale factors of the small arguments. Nothing is typed by hand. The
script checks that

  * each label both files define holds the same words in both (the table is shared),
  * each packed constant used as a scalar has equal lanes,
  * the immediate that s_sin.S loads as pi/32's leading part equals s_cos.S's P_1 label,
  * the table is 2048 bytes, 64 entries of four doubles,

and fails otherwise. Each double is written as the bits of its two .long words (low word first,
as the file stores them), so no decimal or hexadecimal-float conversion is involved.

  dev/intel-sincos-extract.py --write   regenerate src/main/java/.../IntelSinCosTables.java
  dev/intel-sincos-extract.py --check   fail if that file differs from what the sources give

The Payne-Hanek table (PI_INV_TABLE) and PI_4 are not extracted: the first version calls Math
outside the main path (issue 220).
"""
import hashlib
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REF = os.path.join(ROOT, "reference", "bionic-libm-x86_64")
OUT = os.path.join(ROOT, "src", "main", "java", "io", "github", "vecbricks", "vfdlibm",
                   "IntelSinCosTables.java")


def read(name):
    with open(os.path.join(REF, name), "rb") as f:
        raw = f.read()
    return raw.decode("ascii"), hashlib.sha256(raw).hexdigest()


def labels(text):
    """label -> list of 32-bit words of the .long lines between the label and its .type line."""
    out = {}
    cur = None
    for line in text.splitlines():
        m = re.match(r"^([A-Za-z_][A-Za-z_0-9]*):\s*$", line)
        if m:
            cur = m.group(1)
            out[cur] = []
            continue
        if cur is None:
            continue
        m = re.match(r"^\s*\.long\s+(\d+)\s*$", line)
        if m:
            out[cur].append(int(m.group(1)))
        elif re.match(r"^\s*\.type\s", line):
            cur = None
    return {k: v for k, v in out.items() if v}


def doubles(words):
    assert len(words) % 2 == 0
    return [words[i] | (words[i + 1] << 32) for i in range(0, len(words), 2)]


def main():
    sin, sin_hash = read("s_sin.S")
    cos, cos_hash = read("s_cos.S")
    ls, lc = labels(sin), labels(cos)
    shared = ["ONEHALF", "P_2", "SC_4", "Ctable", "SC_2", "SC_3", "SC_1", "PI32INV", "P_3",
              "SIGN_MASK"]
    for name in shared:
        assert ls[name] == lc[name], "label %s differs between s_sin.S and s_cos.S" % name
    imm = re.findall(r"movq\s+\$0x([0-9a-f]{16}),\s*%r8", sin)
    assert len(imm) == 1, imm
    p1 = int(imm[0], 16)
    assert doubles(lc["P_1"]) == [p1], "P_1 immediate of s_sin.S differs from s_cos.S's label"
    assert doubles(ls["P_1"]) == [p1]

    def lanes2(name, words):
        d = doubles(words)
        assert len(d) == 2, name
        return d

    def one(name, words):
        d = doubles(words)
        assert len(d) == 1, name
        return d[0]

    def equal_lanes(name, words):
        d = lanes2(name, words)
        assert d[0] == d[1], "%s lanes differ" % name
        return d[0]

    table = doubles(ls["Ctable"])
    assert len(table) == 256, len(table)
    scalars = [
        ("ONEHALF", equal_lanes("ONEHALF", ls["ONEHALF"]),
         "0.5 as both lanes; the sign of x is OR-ed into the low lane"),
        ("PI32INV", one("PI32INV", ls["PI32INV"]), "32/pi"),
        ("P_1", p1, "pi/32, leading 32 bits (an immediate in s_sin.S, a label in s_cos.S)"),
        ("P_2", equal_lanes("P_2", ls["P_2"]), "pi/32, second 32 bits"),
        ("P_3", one("P_3", ls["P_3"]), "pi/32, remaining 53 bits"),
        ("ALL_ONES", one("ALL_ONES", ls["ALL_ONES"]),
         "0.111...1, s_sin.S's factor for a subnormal x"),
        ("TWO_POW_55", one("TWO_POW_55", ls["TWO_POW_55"]), "2^55"),
        ("TWO_POW_M55", one("TWO_POW_M55", ls["TWO_POW_M55"]), "2^-55"),
        ("ONE", one("ONE", lc["ONE"]), "1.0, s_cos.S's small-argument result is ONE - |x|"),
    ]
    pairs = [("SC_4", lanes2("SC_4", ls["SC_4"])), ("SC_3", lanes2("SC_3", ls["SC_3"])),
             ("SC_2", lanes2("SC_2", ls["SC_2"])), ("SC_1", lanes2("SC_1", ls["SC_1"]))]

    w = []
    w.append("""/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * The constants below are Intel's, read from bionic's s_sin.S and s_cos.S
 * (reference/bionic-libm-x86_64/), which carry this notice:
 *
 * Copyright (c) 2014, Intel Corporation
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 *     * Redistributions of source code must retain the above copyright notice,
 *     * this list of conditions and the following disclaimer.
 *
 *     * Redistributions in binary form must reproduce the above copyright notice,
 *     * this list of conditions and the following disclaimer in the documentation
 *     * and/or other materials provided with the distribution.
 *
 *     * Neither the name of Intel Corporation nor the names of its contributors
 *     * may be used to endorse or promote products derived from this software
 *     * without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
 * ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package io.github.vecbricks.vfdlibm;

/**
 * GENERATED by {@code dev/intel-sincos-extract.py}; do not edit. The constants of Intel's {@code
 * sin} and {@code cos} (issue 220), as the bits of the doubles in bionic's {@code s_sin.S} and
 * {@code s_cos.S}.
 *
 * <p>Sources, as hashed by SHA-256:
 *
 * <ul>
 *   <li>s_sin.S %s
 *   <li>s_cos.S %s
 * </ul>
 *
 * <p>{@link #CTABLE} is the files' {@code Ctable}: 64 entries of four doubles, entry {@code j} for
 * the angle {@code j*pi/32}, in the order {@code [C_hl, S_hi, S_lo, sigma]} (the cosine less its
 * power of two, the high and low parts of twice the sine, and the power of two).
 */
final class IntelSinCosTables {
  private IntelSinCosTables() {}""" % (sin_hash, cos_hash))
    for name, bits, doc in scalars:
        w.append("")
        w.append("  /** %s. */" % doc)
        w.append("  static final double %s = Double.longBitsToDouble(0x%016XL);" % (name, bits))
    for name, (lo, hi) in pairs:
        w.append("")
        w.append("  /** {@code %s}: the low lane's coefficient. */" % name)
        w.append("  static final double %s_LO = Double.longBitsToDouble(0x%016XL);" % (name, lo))
        w.append("")
        w.append("  /** {@code %s}: the high lane's coefficient. */" % name)
        w.append("  static final double %s_HI = Double.longBitsToDouble(0x%016XL);" % (name, hi))
    w.append("")
    w.append("  /** The 64 entries of four doubles, entry j at index 4*j. */")
    w.append("  static final double[] CTABLE = new double[256];")
    w.append("")
    w.append("  private static final long[] CTABLE_BITS = {")
    for i in range(0, 256, 4):
        w.append("    " + ", ".join("0x%016XL" % b for b in table[i:i + 4]) + ",")
    w.append("  };")
    w.append("")
    w.append("  static {")
    w.append("    for (int i = 0; i < CTABLE.length; i++) {")
    w.append("      CTABLE[i] = Double.longBitsToDouble(CTABLE_BITS[i]);")
    w.append("    }")
    w.append("  }")
    w.append("}")
    return "\n".join(w) + "\n"


if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) == 2 else ""
    if mode not in ("--write", "--check"):
        sys.exit(__doc__)
    text = main()
    if mode == "--write":
        with open(OUT, "w", newline="\n") as f:
            f.write(text)
        print("wrote", os.path.relpath(OUT, ROOT))
    else:
        with open(OUT) as f:
            if f.read() != text:
                sys.exit("%s differs from what the sources give; run --write" % OUT)
        print("ok")
