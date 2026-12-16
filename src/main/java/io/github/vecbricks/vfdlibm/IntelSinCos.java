/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * This file is written from bionic's s_sin.S and s_cos.S (reference/bionic-libm-x86_64/),
 * Intel's sin and cos, which carry this notice:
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

import static io.github.vecbricks.vfdlibm.IntelSinCosTables.ALL_ONES;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.CTABLE;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.ONE;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.ONEHALF;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.PI32INV;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.P_1;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.P_2;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.P_3;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_1_HI;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_1_LO;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_2_HI;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_2_LO;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_3_HI;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_3_LO;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_4_HI;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.SC_4_LO;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.TWO_POW_55;
import static io.github.vecbricks.vfdlibm.IntelSinCosTables.TWO_POW_M55;

/**
 * A scalar Java reference of Intel's {@code sin} and {@code cos} for x86_64, transliterated from
 * bionic's {@code s_sin.S} and {@code s_cos.S} (reference/bionic-libm-x86_64/), the code HotSpot's
 * x86 {@code Math.sin} and {@code Math.cos} stubs compute. On an x86 JDK 25 each result equals
 * {@code Math}'s by {@link Double#doubleToRawLongBits}; this is not {@code StrictMath}'s result
 * (about 2% of inputs differ) and is no part of {@link VFdlibm}'s contract. On other hosts {@code
 * Math.sin} is not this algorithm, and nothing here applies.
 *
 * <p>The method, from the files' comments. The main path, {@code 2^-252 <= |x| < 90112}, reduces
 * {@code x = N*(pi/32) + r} with {@code N = trunc(x*(32/pi) + copysign(0.5, x))} and three parts of
 * pi/32 ({@code P_1} and {@code P_2} of 32 bits, so that {@code N*P} is exact, and {@code P_3}),
 * keeping both {@code r} and the correction {@code c}. {@code N mod 64} (for {@code cos}, {@code N
 * + 16}) picks an entry {@code [C_hl, S_hi, S_lo, sigma]} of a 64-entry table, and the result is
 * the sum of four parts, {@code hi + med + pols + corr}, the first two added by two compensated
 * summations whose low parts join the rest in an order fixed by the code. Every operation is a
 * separately rounded add, subtract or multiply, in the assembly's order, with no fused
 * multiply-add and no reassociation: the order is the result. The assembly pairs operations in
 * packed registers; a lane of those is a separate scalar here, named {@code _lo} or {@code _hi}
 * after its constant.
 *
 * <p>Smaller arguments are ported too: {@code sin} returns {@code x * 0.111...1} for a zero or
 * subnormal {@code x} and {@code (2^55 * x - x) * 2^-55} for the other tiny ones, {@code cos}
 * returns {@code 1 - |x|}.
 *
 * <p><b>Not ported yet</b> (issue 220 allows it): {@code |x| >= 90112}, which the assembly reduces
 * by a Payne-Hanek loop, and a NaN or an infinity. Those arguments call {@code Math.sin} or {@code
 * Math.cos}, so a result there is {@code Math}'s by construction and nothing is tested about it.
 */
public final class IntelSinCos {
  private static final long SIGN = 0x8000_0000_0000_0000L;

  /** The assembly's window test: {@code (high word & 0x7fff0000) - 0x30300000}, unsigned. */
  private static final int WINDOW_LOW = 0x3030_0000;

  /** The window's width in the same units, 281346048: {@code 2^-252 <= |x| < 90112}. */
  private static final int WINDOW_SIZE = 281346048;

  private IntelSinCos() {}

  /**
   * Intel's {@code sin}, from {@code s_sin.S}; see the class comment for what is computed here and
   * what is {@code Math.sin}'s.
   *
   * @param x the argument in radians
   * @return {@code Math.sin(x)} on an x86 JDK, bit for bit, for every argument tested; for an
   *     argument outside the ported paths, {@code Math.sin(x)} of whatever host this runs on
   */
  public static double sin(double x) {
    long bits = Double.doubleToRawLongBits(x);
    int w = ((int) (bits >>> 32) & 0x7fff0000) - WINDOW_LOW;
    if (Integer.compareUnsigned(w, WINDOW_SIZE) > 0) {
      if (w > 0) {
        // Not ported yet: |x| >= 90112 (Payne-Hanek in the assembly), NaN and the infinities.
        return Math.sin(x);
      }
      // Below 2^-252. The assembly tests the exponent for zero: x*0.111...1 for a zero or a
      // subnormal x, else 2^-55 * (2^55 * x - x).
      if ((w >>> 20) == 3325) {
        return x * ALL_ONES;
      }
      double t = TWO_POW_55 * x;
      t = t - x;
      return t * TWO_POW_M55;
    }
    // The reduction.
    double y = x * PI32INV;
    double half = Double.longBitsToDouble(Double.doubleToRawLongBits(ONEHALF) | (bits & SIGN));
    y = y + half;
    int n = (int) y;
    double nd = n;
    int e = (n & 63) << 2;
    return reduceAndSum(x, nd, e);
  }

  /**
   * Intel's {@code cos}, from {@code s_cos.S}; see the class comment for what is computed here and
   * what is {@code Math.cos}'s.
   *
   * @param x the argument in radians
   * @return {@code Math.cos(x)} on an x86 JDK, bit for bit, for every argument tested; for an
   *     argument outside the ported paths, {@code Math.cos(x)} of whatever host this runs on
   */
  public static double cos(double x) {
    long bits = Double.doubleToRawLongBits(x);
    int w = ((int) (bits >>> 32) & 0x7fff0000) - WINDOW_LOW;
    if (Integer.compareUnsigned(w, WINDOW_SIZE) > 0) {
      if (w > 0) {
        // Not ported yet: |x| >= 90112 (Payne-Hanek in the assembly), NaN and the infinities.
        return Math.cos(x);
      }
      // Below 2^-252: 1 - |x|, the assembly clears the sign bit and subtracts.
      return ONE - Double.longBitsToDouble(bits & ~SIGN);
    }
    double y = x * PI32INV;
    double half = Double.longBitsToDouble(Double.doubleToRawLongBits(ONEHALF) | (bits & SIGN));
    y = y + half;
    int n = (int) y;
    double nd = n;
    // cos is sin shifted by a quarter turn: s_cos.S adds 1865232 (16 mod 64) to N before the
    // table index, and takes N itself, without the shift, for the reduction.
    int e = ((n + 1865232) & 63) << 2;
    return reduceAndSum(x, nd, e);
  }

  /**
   * The rest of both main paths, which differ only in the table entry: {@code nd} is {@code N} as
   * a double and {@code e} the index of the table entry's first double. The final additions are
   * written in another order in {@code s_cos.S} ({@code ((((k_2 + corr) + k_3) + pols_lo) +
   * pols_hi) + res_hi}, where {@code s_sin.S} adds {@code res_hi} to the same chain), which is the
   * same value: each addition's two operands are the same two doubles, and addition commutes.
   */
  private static double reduceAndSum(double x, double nd, int e) {
    double m1 = nd * P_1;
    double m2 = nd * P_2;
    double m3 = nd * P_3;
    double r1 = x - m1;
    double r = r1 - m2;
    double c1 = r1 - r;
    double c2 = c1 - m2;
    double negC = m3 - c2;

    double chl = CTABLE[e];
    double shi = CTABLE[e + 1];
    double slo = CTABLE[e + 2];
    double sigma = CTABLE[e + 3];

    // The polynomial in the two lanes of the packed registers. Lane lo is multiplied by
    // (C_hl + sigma) r^3, lane hi by S_hi r^2.
    double psc4Lo = SC_4_LO * r1;
    double psc4Hi = SC_4_HI * r1;
    double msc4Lo = psc4Lo * r;
    double msc4Hi = psc4Hi * r;
    double r2 = r * r;
    double msc2Lo = SC_2_LO * r2;
    double msc2Hi = SC_2_HI * r2;
    double r4 = r2 * r2;
    double psc3Lo = msc4Lo + SC_3_LO;
    double psc3Hi = msc4Hi + SC_3_HI;
    double psc1Lo = msc2Lo + SC_1_LO;
    double psc1Hi = msc2Hi + SC_1_HI;
    double msc3Lo = psc3Lo * r4;
    double msc3Hi = psc3Hi * r4;
    double sincosLo = psc1Lo + msc3Lo;
    double sincosHi = psc1Hi + msc3Hi;

    double chlSigma = chl + sigma;
    double scaleLo = (chlSigma * r) * r2;
    double scaleHi = shi * r2;
    double polsLo = sincosLo * scaleLo;
    double polsHi = sincosHi * scaleHi;

    // The correction: (-c) * (-d) + S_lo.
    double negD = shi * r - chlSigma;
    double corr = negC * negD;
    corr = corr + slo;

    // The two compensated summations.
    double rs = sigma * r;
    double med = r * chl;
    double resInt = rs + shi;
    double resHi = med + resInt;
    double k0 = shi - resInt;
    double k1 = resInt - resHi;
    double k2 = k0 + rs;
    double k3 = k1 + med;

    double s = corr + k2;
    s = s + k3;
    s = s + polsLo;
    s = s + polsHi;
    return resHi + s;
  }
}
