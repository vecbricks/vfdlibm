/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.vecbricks.vfdlibm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.SplittableRandom;
import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.opentest4j.AssertionFailedError;

/**
 * The hinges of the lemmas in {@code PROOFS.md}, each tested on the doubles where it would first
 * fail: a test here fails if its hinge were false. The end-to-end check, the lanes against {@code
 * StrictMath} at the fold boundaries, is {@code ExpTest.foldBoundaries}.
 */
class ProofsTest {

  private static final double TWO_M28 = Lanes.fromHi(Exp.HX_TINY);
  /** The first double above the k == 0 domain: high word 0x3fd62e43, low word 0. */
  private static final double REDUCED_MIN = Lanes.fromHi(Exp.HX_HALF_LN2 + 1);
  /** The last double of the near band: high word 0x3ff0a2b1, low word 0xffffffff. */
  private static final double NEAR_MAX =
      Double.longBitsToDouble(Lanes.fromHiBits(Exp.HX_THREE_HALVES_LN2) - 1);

  private static long bits(double d) {
    return Double.doubleToRawLongBits(d);
  }

  /** c = x - t*(P1+t*(P2+t*(P3+t*(P4+t*P5)))), t = x*x: e_exp.c line 146, scalar. */
  private static double c(double x) {
    double t = x * x;
    return x - t * (Exp.P1 + t * (Exp.P2 + t * (Exp.P3 + t * (Exp.P4 + t * Exp.P5))));
  }

  /** The fdlibm far form's argument to the int cast: invln2*x+halF[xsb]. */
  private static double kArg(double x) {
    return Exp.INVLN2 * x + (bits(x) < 0 ? -0.5 : 0.5);
  }

  /**
   * The k == 0 domain sampled: both ends, the neighbours of each, and seeded draws over every
   * binade between, both signs.
   */
  private static double[] kZeroDomain() {
    double hiEnd = Math.nextDown(REDUCED_MIN);
    double[] ends = Inputs.concat(Inputs.around(TWO_M28, 8), Inputs.around(hiEnd, 8));
    SplittableRandom random = new SplittableRandom(800L);
    double[] xs = new double[ends.length + (1 << 16)];
    System.arraycopy(ends, 0, xs, 0, ends.length);
    for (int i = ends.length; i < xs.length; i++) {
      xs[i] = Math.scalb(1.0 + random.nextDouble(), random.nextInt(-28, -1));
    }
    double[] both = new double[2 * xs.length];
    int next = 0;
    for (double x : xs) {
      if (Math.abs(x) >= TWO_M28 && Math.abs(x) < REDUCED_MIN) {
        both[next++] = x;
        both[next++] = -x;
      }
    }
    return Arrays.copyOf(both, next);
  }

  // L1: the k == 0 path is the general tail with hi = x, lo = +0, k = 0.

  /** L1 (a): with t = +0, hi = x - t*ln2HI and r = hi - t*ln2LO are x itself, bit for bit. */
  @Test
  void l1ZeroReductionLeavesX() {
    double t = 0.0;
    for (double x : kZeroDomain()) {
      double hi = x - t * Exp.LN2HI_0;
      double lo = t * Exp.LN2LO_0;
      assertEquals(bits(0.0), bits(lo));
      assertEquals(bits(x), bits(hi - lo), Oracle.hex(x));
    }
  }

  /**
   * L1 (b), (c): on the k == 0 domain c is in (-0.37, 0.37) with x's sign, q = (x*c)/(2.0-c) is
   * positive and normal, (x*c)/(c-2.0) is -q bit for bit, and the general tail equals line 147.
   */
  @Test
  void l1SignSymmetryAndPositiveQuotient() {
    for (double x : kZeroDomain()) {
      String at = Oracle.hex(x);
      double c = c(x);
      assertTrue(Math.abs(c) < 0.37, at);
      assertEquals(Math.signum(x), Math.signum(c), at);
      assertTrue(Math.abs(c) >= 0.94 * Math.abs(x), at);
      double q = (x * c) / (2.0 - c);
      assertTrue(q >= Double.MIN_NORMAL, at);
      assertEquals(bits(-q), bits((x * c) / (c - 2.0)), at);
      double general = 1.0 - ((0.0 - q) - x);
      double kZero = 1.0 - ((x * c) / (c - 2.0) - x);
      assertEquals(bits(kZero), bits(general), at);
    }
  }

  /**
   * L1 (d): k must be forced to 0 by the high-word test, not taken from the formula: at the top of
   * the k == 0 domain's high word, above 0.5 ln2, the formula gives k = 1.
   */
  @Test
  void l1KIsForcedByTheHighWordTest() {
    double x = Math.nextDown(REDUCED_MIN);
    assertEquals(Exp.HX_HALF_LN2, (int) (bits(x) >>> 32));
    assertEquals(1, (int) kArg(x));
    assertEquals(-1, (int) kArg(-x));
    // The first double of that word whose result the formula's k would change: the far form
    // with k = 1 is not exp there, the k == 0 tail is.
    double w = Double.longBitsToDouble(0x3fd62e42_fefa3a08L);
    assertEquals(1, (int) kArg(w));
    assertNotEquals(bits(StrictMath.exp(w)), bits(farForm(w, 1)));
    assertEquals(bits(StrictMath.exp(w)), bits(farForm(w, 0)));
  }

  /**
   * L1's sat check: the domain's top word changed by one, 0x3fd62e43, is refuted. The k == 0 tail
   * still gives exp at that word's low words 0 and 1, both signs, and first differs at low word 4
   * (positive) and 0x1f (negative).
   */
  @Test
  void l1DomainWidenedByAWordIsRefuted() {
    for (long b : new long[] {
      0x3fd62e43_00000000L, 0x3fd62e43_00000001L, 0xbfd62e43_00000000L, 0xbfd62e43_00000001L
    }) {
      double x = Double.longBitsToDouble(b);
      assertEquals(bits(StrictMath.exp(x)), bits(farForm(x, 0)), Oracle.hex(x));
    }
    for (long b : new long[] {0x3fd62e43_00000004L, 0xbfd62e43_0000001fL}) {
      double x = Double.longBitsToDouble(b);
      assertNotEquals(bits(StrictMath.exp(x)), bits(farForm(x, 0)), Oracle.hex(x));
    }
  }

  /** e_exp.c's far form and general tail for a given k, scalar, with the exponent add. */
  private static double farForm(double x, int k) {
    double t = k;
    double hi = x - t * Exp.LN2HI_0;
    double lo = t * Exp.LN2LO_0;
    double r = hi - lo;
    double c = c(r);
    double y = 1.0 - ((lo - (r * c) / (2.0 - c)) - hi);
    return Double.longBitsToDouble(bits(y) + ((long) k << 52));
  }

  // L2: the near band's form is the far form.

  /**
   * L2: at the band's boundary doubles the far form's argument lies in (1, 2) in magnitude, with
   * the margins PROOFS.md quotes; by monotonicity so does every double between, and k = +-1.
   * One word outside the band at either end the bound fails (the sat checks).
   */
  @Test
  void l2BandBoundariesGiveKOfOne() {
    double lo = kArg(REDUCED_MIN);
    double hi = kArg(NEAR_MAX);
    assertTrue(lo - 1.0 >= 1.37e-9, "lower margin " + (lo - 1.0));
    assertTrue(2.0 - hi >= 3.39e-7, "upper margin " + (2.0 - hi));
    assertTrue(lo < 1.0 + 1.38e-9 && 2.0 - hi < 3.40e-7, "margins as quoted");
    for (double x : new double[] {REDUCED_MIN, NEAR_MAX}) {
      assertEquals(1, (int) kArg(x));
      assertEquals(-1, (int) kArg(-x));
      assertEquals(bits(-kArg(x)), bits(kArg(-x)));
    }
    // The band widened by a word: the lower word's first double gives k = 0, and past the top
    // word, x = 0x3ff0a2b2ffffffff, the far form gives k = 2, not the near form's 1.
    assertEquals(0, (int) kArg(Lanes.fromHi(Exp.HX_HALF_LN2)));
    long aboveTop = Lanes.fromHiBits(Exp.HX_THREE_HALVES_LN2) | 0xffffffffL;
    assertEquals(2, (int) kArg(Double.longBitsToDouble(aboveTop)));
  }

  /** L2: inside the band, k = +-1 and the far form's hi, lo and k are the near form's. */
  @Test
  void l2FarFormIsNearForm() {
    assertEquals(bits(Exp.LN2HI_1), bits(-Exp.LN2HI_0));
    assertEquals(bits(Exp.LN2LO_1), bits(-Exp.LN2LO_0));
    double[] xs = Inputs.concat(Inputs.around(REDUCED_MIN, 8), Inputs.around(NEAR_MAX, 8),
        Inputs.uniform(802L, 1 << 16, REDUCED_MIN, NEAR_MAX));
    for (double ax : xs) {
      if (ax < REDUCED_MIN || ax > NEAR_MAX) {
        continue;
      }
      for (double x : new double[] {ax, -ax}) {
        String at = Oracle.hex(x);
        int xsb = x < 0 ? 1 : 0;
        int k = (int) kArg(x);
        assertEquals(1 - 2 * xsb, k, at);
        double t = k;
        double hiFar = x - t * Exp.LN2HI_0;
        double loFar = t * Exp.LN2LO_0;
        double hiNear = x - (xsb == 0 ? Exp.LN2HI_0 : Exp.LN2HI_1);
        double loNear = xsb == 0 ? Exp.LN2LO_0 : Exp.LN2LO_1;
        assertEquals(bits(hiNear), bits(hiFar), at);
        assertEquals(bits(loNear), bits(loFar), at);
      }
    }
  }

  // L3: the high-word compares as one signed 64-bit compare.

  /**
   * L3's hinges: absBits clears every sign bit, NaNs included, so each lane is a non-negative
   * long; every exp threshold h is in [0, 0x7fffffff), so h << 32 and h << 32 - 1 do not wrap.
   * Without the cleared sign a sign-set NaN would miss the filter.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l3AbsBitsAreNonNegative(VectorWidth width) {
    var species = width.species();
    double[] xs = Inputs.concat(Inputs.specials(), Inputs.sampled(803L, 1 << 12));
    int n = species.length();
    for (int base = 0; base + n <= xs.length; base += n) {
      LongVector bits = Lanes.bits(DoubleVector.fromArray(species, xs, base));
      long[] abs = Lanes.absBits(bits).toArray();
      for (int i = 0; i < n; i++) {
        assertTrue(abs[i] >= 0, Oracle.hex(xs[base + i]));
        assertEquals(bits(xs[base + i]) & Long.MAX_VALUE, abs[i]);
      }
    }
    for (int h : new int[] {
        Exp.HX_FILTER, Exp.HX_HALF_LN2, Exp.HX_THREE_HALVES_LN2, Exp.HX_TINY, Exp.HX_NON_FINITE}) {
      assertTrue(h >= 0 && h < 0x7fffffff);
      assertTrue(Lanes.fromHiBits(h) - 1 >= -1 && Lanes.fromHiBits(h + 1) > 0);
    }
    double negativeNan = Double.longBitsToDouble(0xfff8_0000_0000_0000L);
    LongVector raw = Lanes.bits(DoubleVector.broadcast(species, negativeNan));
    assertFalse(Lanes.hiAtLeast(raw, Exp.HX_FILTER).anyTrue(), "raw bits, sign set");
    VectorMask<Long> cleared = Lanes.hiAtLeast(Lanes.absBits(raw), Exp.HX_FILTER);
    assertTrue(cleared.allTrue(), "sign cleared");
  }

  // L4: the tiny lanes are not folded.

  /**
   * L4: at x = 5 * 2^-53, 1 + x is a tie that rounds to even, StrictMath.exp's result, while the
   * general tail with k = 0 rounds the larger x + q up past it.
   */
  @Test
  void l4TinyLanesCannotBeFolded() {
    double x = 5 * 0x1p-53;
    assertTrue(Math.abs(x) < TWO_M28);
    double c = c(x);
    double q = (x * c) / (2.0 - c);
    double folded = 1.0 - ((0.0 - q) - x);
    assertEquals(bits(0x1.0000000000002p0), bits(1.0 + x));
    assertEquals(bits(1.0 + x), bits(StrictMath.exp(x)));
    assertEquals(bits(0x1.0000000000003p0), bits(folded));
    assertNotEquals(bits(StrictMath.exp(x)), bits(folded));
  }

  // L5: halF[xsb] from the sign bit.

  /** L5: 0.5 with x's sign bit is halF[xsb], for both signs and the signed zeros and NaNs. */
  @Test
  void l5HalfFromSignBit() {
    for (double x : Inputs.specials()) {
      long half = (bits(x) & Long.MIN_VALUE) | bits(0.5);
      assertEquals(bits(bits(x) < 0 ? -0.5 : 0.5), half, Oracle.hex(x));
    }
  }

  // L6: log's k == 0 forms are its k != 0 forms with dk = +0.

  /**
   * log's lines 109-113 for one double, scalar, as the C computes them: {@code {xn, f, k}} with
   * {@code xn} the normalized {@code x} or {@code x/2} and {@code f = xn - 1.0}. Any bit pattern
   * is accepted; for a rare one the values are what the vector body computes and discards.
   */
  private static double[] logReduce(double x) {
    long b = bits(x);
    int hx = (int) (b >> 32);
    int k = (hx >> 20) - 1023;
    hx &= 0x000fffff;
    int i = (hx + Log.SQRT2_SPLIT) & 0x100000;
    long hi = (hx | (i ^ 0x3ff00000)) & 0xffffffffL;
    double xn = Double.longBitsToDouble((hi << 32) | (b & 0xffffffffL));
    k += i >> 20;
    return new double[] {xn, xn - 1.0, k};
  }

  /** The three non-exact returns of e_log.c's k != 0 forms with the given dk, scalar. */
  private static double[] kNonZeroForms(double f, double dk) {
    double s = f / (2.0 + f);
    double z = s * s;
    double w = z * z;
    double t1 = w * (Log.LG2 + w * (Log.LG4 + w * Log.LG6));
    double t2 = z * (Log.LG1 + w * (Log.LG3 + w * (Log.LG5 + w * Log.LG7)));
    double r = t2 + t1;
    double hfsq = 0.5 * f * f;
    double rSmall = f * f * (0.5 - Log.THIRD * f);
    double dkHi = dk * Log.LN2_HI;
    double dkLo = dk * Log.LN2_LO;
    return new double[] {
      dkHi - ((s * (f - r) - dkLo) - f),
      dkHi - ((hfsq - (s * (hfsq + r) + dkLo)) - f),
      dkHi - ((rSmall - dkLo) - f),
      dkHi + dkLo
    };
  }

  /** The same returns' k == 0 forms, scalar, as e_log.c writes them. */
  private static double[] kZeroForms(double f) {
    double s = f / (2.0 + f);
    double z = s * s;
    double w = z * z;
    double t1 = w * (Log.LG2 + w * (Log.LG4 + w * Log.LG6));
    double t2 = z * (Log.LG1 + w * (Log.LG3 + w * (Log.LG5 + w * Log.LG7)));
    double r = t2 + t1;
    double hfsq = 0.5 * f * f;
    double rSmall = f * f * (0.5 - Log.THIRD * f);
    return new double[] {f - s * (f - r), f - (hfsq - s * (hfsq + r)), f - rSmall, Log.ZERO};
  }

  /**
   * The k == 0 lanes, [sqrt(2)/2, sqrt(2)): both ends and their neighbours (the ones outside
   * have k = +-1 and are skipped where k == 0 is the hypothesis), 1.0 and its
   * neighbours, each high word's edges near 1.0, and seeded draws.
   */
  private static double[] logKZeroDomain() {
    double lo = Lanes.fromHi(0x3fe6a09c);
    double hi = Lanes.fromHi(0x3ff6a09c);
    SplittableRandom random = new SplittableRandom(810L);
    double[] draws = new double[1 << 16];
    for (int i = 0; i < draws.length; i++) {
      draws[i] = random.nextDouble(lo, hi);
    }
    return Inputs.concat(Inputs.around(lo, 64), Inputs.around(hi, 64), Inputs.around(1.0, 4096),
        Inputs.around(Lanes.fromHi(0x3ff00001), 64), Inputs.around(Lanes.fromHi(0x3fefffff), 64),
        draws);
  }

  /**
   * L6 (H8): dk is +0 on the k == 0 lanes, by I2D of 0 and by the exact conversion of L7 alike,
   * and +0 times ln2_hi or ln2_lo is +0. Had dk been -0, both products would be -0, and the f ==
   * 0 lane's {@code dk*ln2_hi+dk*ln2_lo} would be -0, not the C's zero.
   */
  @Test
  void l6ZeroDkIsPositiveZero() {
    int k = 0;
    double dk = k;
    assertEquals(0L, bits(dk));
    assertEquals(0L, bits(dk * Log.LN2_HI));
    assertEquals(0L, bits(dk * Log.LN2_LO));
    assertEquals(0L, bits(dk * Log.LN2_HI + dk * Log.LN2_LO));
    double negative = -0.0;
    assertEquals(Long.MIN_VALUE, bits(negative * Log.LN2_HI + negative * Log.LN2_LO));
  }

  /**
   * L6 (H9): f = xn - 1.0 is never -0, nor a NaN or infinite, on any lane, rare ones included:
   * xn's high word has a clear sign and the exponent of [0.5, 2), the subtraction is exact
   * (Sterbenz) and zero only at xn = 1.0, where it is +0. Over the specials, sampled patterns
   * of every kind and the branch words' edges.
   */
  @Test
  void l6FIsNeverNegativeZero() {
    double[] xs = Inputs.concat(Inputs.specials(), Inputs.sampled(811L, 1 << 16),
        logKZeroDomain(), Inputs.uniform(812L, 1 << 12, 0.0, Double.MIN_NORMAL));
    for (double x : xs) {
      double[] red = logReduce(x);
      double xn = red[0];
      double f = red[1];
      String at = Oracle.hex(x);
      assertTrue(xn >= 0.5 && xn < 2.0, at);
      assertTrue(Double.isFinite(f), at);
      assertTrue(bits(f) != Long.MIN_VALUE, at);
      assertEquals(xn == 1.0, f == 0.0, at);
      assertEquals(new BigDecimal(xn).subtract(BigDecimal.ONE),
          new BigDecimal(f), at);
    }
  }

  /**
   * L6: on the k == 0 lanes every k != 0 form with dk = +0 gives the k == 0 form's bits, each
   * form on every lane (not only the lanes that keep it), so the identity is checked wherever
   * the vector body computes it; form (d)'s {@code +0 + +0} is the C's zero on every lane, the
   * f == 0 ones and the rest. And the band's {@code s*(hfsq+R)} is never -0 there, nor is any
   * lane's hfsq (H10).
   */
  @Test
  void l6FoldedFormsAreTheKZeroForms() {
    for (double x : logKZeroDomain()) {
      double[] red = logReduce(x);
      String at = Oracle.hex(x);
      boolean kZero = x >= Lanes.fromHi(0x3fe6a09c) && x < Lanes.fromHi(0x3ff6a09c);
      assertEquals(kZero, (int) red[2] == 0, at);
      if (!kZero) {
        continue;
      }
      double f = red[1];
      double[] folded = kNonZeroForms(f, 0.0);
      double[] c = kZeroForms(f);
      for (int form = 0; form < c.length; form++) {
        assertEquals(bits(c[form]), bits(folded[form]), at + " form " + form);
      }
      double hfsq = 0.5 * f * f;
      assertTrue(bits(hfsq) >= 0, at);
      double s = f / (2.0 + f);
      double z = s * s;
      double w = z * z;
      double r = z * (Log.LG1 + w * (Log.LG3 + w * (Log.LG5 + w * Log.LG7)))
          + w * (Log.LG2 + w * (Log.LG4 + w * Log.LG6));
      double shr = s * (hfsq + r);
      assertTrue(f == 0.0 || shr != 0.0, at);
      assertTrue(bits(shr) != Long.MIN_VALUE, at);
    }
  }

  /**
   * L6's hinge, refuted: with f = -0, the case H9 excludes, the fold is not the C. For B = +0 the
   * C's k == 0 form {@code f - B} is -0 and the k != 0 form with dk = +0 gives +0; and with dk =
   * -0 (H8 false) the f == 0 lane would give -0 for the C's zero.
   */
  @Test
  void l6HingesRefuted() {
    double f = -0.0;
    double b = 0.0;
    double dk = 0.0;
    assertEquals(Long.MIN_VALUE, bits(f - b));
    assertEquals(0L, bits(dk * Log.LN2_HI - ((b - dk * Log.LN2_LO) - f)));
    double hfsq = -0.0;
    double shr = -0.0;
    // H10 false: hfsq = -0 with s*(hfsq+R) = -0 makes shr + (+0) a different operand.
    assertNotEquals(bits(hfsq - shr), bits(hfsq - (shr + 0.0)));
  }

  // L7: dk without L2D.

  /** L7's conversion, as Log computes it. */
  private static double exactDk(long k) {
    return Double.longBitsToDouble(k + Log.DK_MAGIC_BITS) - Log.DK_MAGIC;
  }

  /**
   * L7: fromBits(k + DK_MAGIC_BITS) - DK_MAGIC has the bits of Java's (double)k, I2D's and the
   * C's cast, for every k log can reach, [-1077, 3073], and at the domain's ends and sampled
   * longs in [-2^51, 2^51); +0.0 at k = 0. Just outside the domain, at 2^51 + 1 and -2^51 - 1,
   * and with the constant's bits one more, it is not k: the hinges, refuted.
   */
  @Test
  void l7ExactConversionIsI2D() {
    assertEquals(bits(Log.DK_MAGIC), Log.DK_MAGIC_BITS);
    assertEquals(0L, bits(exactDk(0)));
    for (long k = -1077; k <= 3073; k++) {
      assertEquals(bits((double) k), bits(exactDk(k)), Long.toString(k));
    }
    SplittableRandom random = new SplittableRandom(820L);
    long top = 1L << 51;
    for (int n = 0; n < 1 << 16; n++) {
      long k = random.nextLong(-top, top);
      assertEquals(bits((double) k), bits(exactDk(k)), Long.toString(k));
    }
    for (long k : new long[] {-top, -top + 1, top - 1, top}) {
      assertEquals(bits((double) k), bits(exactDk(k)), Long.toString(k));
    }
    assertNotEquals(bits((double) (top + 1)), bits(exactDk(top + 1)));
    assertNotEquals(bits((double) (-top - 1)), bits(exactDk(-top - 1)));
    assertNotEquals(0L,
        bits(Double.longBitsToDouble(Log.DK_MAGIC_BITS + 1) - Log.DK_MAGIC));
  }

  // L8: the C's int words in long lanes.

  /**
   * L8: for every bit pattern with the sign clear, the long-lane words Log computes are the C's
   * int words, widened, and kBits is the C's k plus DK_MAGIC_BITS (with the subnormal's -54
   * too); for every pattern, either sign, k lies in [-1077, 3073]. A negative pattern's high word
   * is not the C's: the sign hypothesis, refuted.
   */
  @Test
  void l8LongWordsAreTheCsInts() {
    double[] xs = Inputs.concat(Inputs.specials(), Inputs.sampled(821L, 1 << 16),
        logKZeroDomain(), Inputs.uniform(822L, 1 << 12, 0.0, Double.MIN_NORMAL));
    for (double x : xs) {
      for (double v : new double[] {x, x * Log.TWO54}) {
        long b = bits(v);
        String at = Oracle.hex(v);
        long hx = b >>> 32;
        long hxm = hx & 0x000fffff;
        long i = (hxm + Log.SQRT2_SPLIT) & 0x100000;
        long newhi = hxm | (i ^ 0x3ff00000);
        long kBits = ((hx >>> 20) + (Log.DK_MAGIC_BITS - 1023)) + (i >>> 20);
        long k = kBits - Log.DK_MAGIC_BITS;
        // The blended arm's subnormal lanes subtract 54 more, so its k is at least -1077, L7's
        // lower end.
        assertTrue(k >= -1023 && k <= 3073, at);
        int chx = (int) (b >> 32);
        if (b < 0) {
          assertNotEquals((long) chx, hx, at);
          continue;
        }
        int chxm = chx & 0x000fffff;
        int ci = (chxm + Log.SQRT2_SPLIT) & 0x100000;
        assertEquals((long) chx, hx, at);
        assertEquals((long) chxm, hxm, at);
        assertEquals((long) ci, i, at);
        assertEquals((long) (chxm | (ci ^ 0x3ff00000)), newhi, at);
        assertEquals((long) (((chx >> 20) - 1023) + (ci >> 20)), k, at);
        assertEquals(((0x000fffff & (2 + chxm)) < 3), ((hxm + 2) & 0x000fffff) < 3, at);
        assertEquals(((chxm - Log.HX_BAND_LO) | (Log.HX_BAND_HI - chxm)) > 0,
            ((hxm - Log.HX_BAND_LO) | (Log.HX_BAND_HI - hxm)) > 0, at);
      }
    }
  }

  // L9: the common and subnormal lanes by one biased compare.

  /** L9's compare, as Log writes it. */
  private static boolean biased(long b, long lo, long hi) {
    return b + (Long.MIN_VALUE - lo) < Long.MIN_VALUE + (hi - lo);
  }

  /**
   * L9: the biased compare is the C's tests for the common lanes and the subnormals, on the
   * specials, sampled patterns and both sides of each bound; without the bias a negative
   * pattern would pass as common (the hinge, refuted).
   */
  @Test
  void l9RangeComparesAreTheCs() {
    double[] xs = Inputs.concat(Inputs.specials(), Inputs.sampled(823L, 1 << 16));
    long[] edges = {0, 1, -1, Long.MIN_VALUE, Long.MAX_VALUE, Log.COMMON_LO - 1, Log.COMMON_LO,
        Log.COMMON_HI - 1, Log.COMMON_HI, Log.COMMON_HI + 1, Long.MIN_VALUE + Log.COMMON_LO};
    long[] all = new long[xs.length + edges.length];
    for (int n = 0; n < xs.length; n++) {
      all[n] = bits(xs[n]);
    }
    System.arraycopy(edges, 0, all, xs.length, edges.length);
    for (long b : all) {
      int hx = (int) (b >> 32);
      int lx = (int) b;
      String at = Long.toHexString(b);
      boolean common = !(hx < Log.HX_MIN_NORMAL) && !(hx >= Log.HX_NON_FINITE);
      boolean sub = hx < Log.HX_MIN_NORMAL && ((hx & 0x7fffffff) | lx) != 0 && !(hx < 0);
      assertEquals(common, biased(b, Log.COMMON_LO, Log.COMMON_HI), at);
      assertEquals(sub, biased(b, 1, Log.COMMON_LO), at);
    }
    long negative = Double.doubleToRawLongBits(-1.0);
    assertTrue(negative - Log.COMMON_LO < Log.COMMON_HI - Log.COMMON_LO);
    assertFalse(biased(negative, Log.COMMON_LO, Log.COMMON_HI));
  }

  // L10: expm1's reduction is exp's, with exp's folds.

  /**
   * expm1's k == 0 domain sampled, 2^-54 <= |x| <= the top of word 0x3fd62e42: both ends, the
   * neighbours of each, and seeded draws over every binade between, both signs.
   */
  private static double[] expm1KZeroDomain() {
    double lowEnd = Lanes.fromHi(Expm1.HX_TINY);
    double hiEnd = Math.nextDown(Lanes.fromHi(Expm1.HX_HALF_LN2 + 1));
    double[] ends = Inputs.concat(Inputs.around(lowEnd, 8), Inputs.around(hiEnd, 8));
    SplittableRandom random = new SplittableRandom(900L);
    double[] xs = new double[ends.length + (1 << 16)];
    System.arraycopy(ends, 0, xs, 0, ends.length);
    for (int i = ends.length; i < xs.length; i++) {
      xs[i] = Math.scalb(1.0 + random.nextDouble(), random.nextInt(-54, -1));
    }
    double[] both = new double[2 * xs.length];
    int next = 0;
    for (double x : xs) {
      if (Math.abs(x) >= lowEnd && Math.abs(x) <= hiEnd) {
        both[next++] = x;
        both[next++] = -x;
      }
    }
    return Arrays.copyOf(both, next);
  }

  /**
   * L10 (a), the hinge that carries exp's L2 and L5 over: expm1's invln2, ln2_hi, ln2_lo, the
   * bits of 0.5 and the two words of its reduction are exp's, bit for bit; and the C's near form
   * for a negative x, {@code x + ln2_hi} and {@code -ln2_lo}, is exp's {@code x - ln2HI[1]} and
   * {@code ln2LO[1]}, over the band's ends and seeded draws.
   */
  @Test
  void l10ReductionIsExps() {
    assertEquals(bits(Exp.INVLN2), bits(Expm1.INVLN2));
    assertEquals(bits(Exp.LN2HI_0), bits(Expm1.LN2_HI));
    assertEquals(bits(Exp.LN2LO_0), bits(Expm1.LN2_LO));
    assertEquals(Exp.HALF_BITS, Expm1.HALF_BITS);
    assertEquals(Exp.HX_HALF_LN2, Expm1.HX_HALF_LN2);
    assertEquals(Exp.HX_THREE_HALVES_LN2, Expm1.HX_THREE_HALVES_LN2);
    assertEquals(bits(Exp.LN2LO_1), bits(-Expm1.LN2_LO));
    double[] xs = Inputs.concat(Inputs.around(REDUCED_MIN, 8), Inputs.around(NEAR_MAX, 8),
        Inputs.uniform(901L, 1 << 16, REDUCED_MIN, NEAR_MAX));
    for (double ax : xs) {
      if (ax < REDUCED_MIN || ax > NEAR_MAX) {
        continue;
      }
      double x = -ax;
      int k = (int) kArg(x);
      assertEquals(-1, k, Oracle.hex(x));
      double t = k;
      assertEquals(bits(x + Expm1.LN2_HI), bits(x - t * Expm1.LN2_HI), Oracle.hex(x));
      assertEquals(bits(-Expm1.LN2_LO), bits(t * Expm1.LN2_LO), Oracle.hex(x));
    }
  }

  /**
   * L10 (b): with k forced to 0, t = +0, so hi = x, lo = +0, r = hi - lo = x and c = (hi-r)-lo
   * = +0, bit for bit, over expm1's k == 0 domain, both signs.
   */
  @Test
  void l10UnreducedLanesKeepXWithZeroCorrection() {
    double t = 0.0;
    for (double x : expm1KZeroDomain()) {
      String at = Oracle.hex(x);
      double hi = x - t * Expm1.LN2_HI;
      double lo = t * Expm1.LN2_LO;
      double r = hi - lo;
      assertEquals(bits(x), bits(hi), at);
      assertEquals(bits(0.0), bits(lo), at);
      assertEquals(bits(x), bits(r), at);
      assertEquals(bits(0.0), bits((hi - r) - lo), at);
    }
  }

  /**
   * H14: k must be forced to 0 by the high-word test. At the top of word 0x3fd62e42 the
   * formula gives k = +-1, and at the first such doubles from the top whose result it changes,
   * {@code 0x3fd62e42_ffffffec} and {@code 0xbfd62e42_fffffff3}, the C reduced with that k is not
   * StrictMath.expm1, while the C as written is.
   */
  @Test
  void l10KIsForcedByTheHighWordTest() {
    for (long b : Expm1ProofFiles.witnesses()) {
      double x = Double.longBitsToDouble(b);
      String at = Oracle.hex(x);
      assertEquals(x > 0 ? 1 : -1, (int) kArg(x), at);
      assertEquals(bits(StrictMath.expm1(x)), bits(Expm1Test.cExpm1(x, false)), at);
      assertNotEquals(bits(StrictMath.expm1(x)), bits(Expm1Test.cExpm1(x, true)), at);
    }
    // Above each, to the top of the word, the unforced k still gives the right double: these
    // are the first witnesses, so the test of the word's top doubles alone would miss them.
    for (long w : Expm1ProofFiles.witnesses()) {
      for (long low = 0xffffffffL; low > (w & Lanes.LOW_WORD); low--) {
        double x = Double.longBitsToDouble((w & ~Lanes.LOW_WORD) | low);
        assertEquals(bits(StrictMath.expm1(x)), bits(Expm1Test.cExpm1(x, true)), Oracle.hex(x));
      }
    }
  }

  // L11: expm1's k == 0 return through the k != 0 inner term.

  /**
   * L11: on the k == 0 domain, with c = +0 (L10 (b)), the inner term (r*(e-c)-c)-hxs is line
   * 189's r*e-hxs bit for bit, so r minus it is the C's k == 0 return; and e - (+0) and v - (+0)
   * are e and v, -0 included.
   */
  @Test
  void l11KZeroReturnIsTheInnerTermsForm() {
    double c = 0.0;
    assertEquals(bits(-0.0), bits(-0.0 - c));
    for (double r : expm1KZeroDomain()) {
      String at = Oracle.hex(r);
      double hfx = 0.5 * r;
      double hxs = r * hfx;
      double r1 = 1.0 + hxs * (Expm1.Q1 + hxs * (Expm1.Q2 + hxs * (Expm1.Q3 + hxs
          * (Expm1.Q4 + hxs * Expm1.Q5))));
      double t = 3.0 - r1 * hfx;
      double e = hxs * ((r1 - t) / (6.0 - r * t));
      // The encoding checks e - (+0) and v - (+0) for zeros and for normal doubles; that e
      // and v = r*e are normal here, never subnormal, is this bound.
      assertTrue(Math.abs(e) >= Double.MIN_NORMAL, at);
      assertTrue(Math.abs(r * e) >= Double.MIN_NORMAL, at);
      assertEquals(bits(e), bits(e - c), at);
      assertEquals(bits(r * e), bits(r * (e - c) - c), at);
      double inner = (r * (e - c) - c) - hxs;
      assertEquals(bits(r * e - hxs), bits(inner), at);
      assertEquals(bits(r - (r * e - hxs)), bits(r - inner), at);
      assertEquals(bits(StrictMath.expm1(r)), bits(r - inner), at);
    }
  }

  // L13: a blend of branches computes the C's branch on each lane.

  /** The compare of the models below: {@code ix < 0x3ff00000}, the high word of |x| below 1. */
  private static final int L13_WORD = 0x3ff00000;

  /** e_sinh.c lines 65-66's shape in scalar Java, as the C writes it. */
  private static double l13SinhShape(double x, double t) {
    int ix = (int) (bits(x) >>> 32) & 0x7fffffff;
    if (ix < L13_WORD) {
      return 2.0 * t - t * t / (t + 1.0);
    }
    return t + t / (t + 1.0);
  }

  /** The two branches of {@link #l13SinhShape}, each computed whole. */
  private static double l13SinhFirst(double t) {
    return 2.0 * t - t * t / (t + 1.0);
  }

  private static double l13SinhSecond(double t) {
    return t + t / (t + 1.0);
  }

  /** A branch that is NaN where the other is not: {@code t + 1} below 1, {@code sqrt(t)} above. */
  private static double l13SqrtShape(double x, double t) {
    int ix = (int) (bits(x) >>> 32) & 0x7fffffff;
    if (ix < L13_WORD) {
      return t + 1.0;
    }
    return Math.sqrt(t);
  }

  private static VectorMask<Double> l13Below(DoubleVector x, int word) {
    IntVector ix = Lanes.hiInt(x, Lanes.intSpecies(x.species())).and(0x7fffffff);
    return ix.compare(VectorOperators.LT, word).cast(x.species());
  }

  /** The port's shape: operands blended by the mask, one shared division, the sums blended. */
  private static DoubleVector l13SinhVector(DoubleVector x, DoubleVector t, int word) {
    VectorMask<Double> below = l13Below(x, word);
    DoubleVector q = t.blend(t.mul(t), below).div(t.add(1.0));
    return t.add(q).blend(t.mul(2.0).sub(q), below);
  }

  /** The select as arithmetic, {@code first*m + second*(1-m)}: the shape H4 excludes. */
  private static DoubleVector l13SinhArithmetic(DoubleVector x, DoubleVector t) {
    VectorMask<Double> below = l13Below(x, L13_WORD);
    DoubleVector m = DoubleVector.zero(x.species()).blend(1.0, below);
    DoubleVector qFirst = t.mul(t).div(t.add(1.0));
    DoubleVector qSecond = t.div(t.add(1.0));
    DoubleVector first = t.mul(2.0).sub(qFirst);
    DoubleVector second = t.add(qSecond);
    return first.mul(m).add(second.mul(m.neg().add(1.0)));
  }

  private static DoubleVector l13SqrtVector(DoubleVector x, DoubleVector t, int word) {
    return t.lanewise(VectorOperators.SQRT).blend(t.add(1.0), l13Below(x, word));
  }

  private static DoubleVector l13SqrtArithmetic(DoubleVector x, DoubleVector t) {
    VectorMask<Double> below = l13Below(x, L13_WORD);
    DoubleVector m = DoubleVector.zero(x.species()).blend(1.0, below);
    return t.add(1.0).mul(m).add(t.lanewise(VectorOperators.SQRT).mul(m.neg().add(1.0)));
  }

  /** x on both sides of the compare, with every neighbour of 1.0's word, both signs. */
  private static double[] l13Xs() {
    double[] near = Inputs.concat(Inputs.around(1.0, 8), Inputs.around(Math.nextDown(1.0), 8));
    double[] xs = Inputs.concat(near, Inputs.around(Lanes.fromHi(L13_WORD - 1), 4),
        Inputs.around(Lanes.fromHi(L13_WORD + 1), 4),
        new double[] {0.0, 1e-300, 0.25, 0.5, 2.0, 22.0, 1e300, Double.POSITIVE_INFINITY,
            Double.NaN});
    double[] both = new double[2 * xs.length];
    for (int i = 0; i < xs.length; i++) {
      both[2 * i] = xs[i];
      both[2 * i + 1] = -xs[i];
    }
    return both;
  }

  /** t with a finite and an infinite discarded value, a NaN one, the zeros, and draws. */
  private static double[] l13Ts() {
    double[] fixed = {
      -1.0, -4.0, -2.0, -0.5, 0.0, -0.0, 1e-300, 0.5, 1.0, 3.0, 1e155, 1e200, Double.MAX_VALUE,
      Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, Double.MIN_VALUE
    };
    return Inputs.concat(fixed, Inputs.uniform(1300L, 48, -3.0, 3.0));
  }

  /** Non-vacuity: the inputs do exercise what the lemma says it survives. */
  @Test
  void l13InputsAreNotVacuous() {
    Inputs.Pairs p = Inputs.cross(l13Xs(), l13Ts());
    int branchesDiffer = 0;
    int discardedInfinite = 0;
    int discardedNaN = 0;
    for (int i = 0; i < p.x().length; i++) {
      double x = p.x()[i];
      double t = p.y()[i];
      int ix = (int) (bits(x) >>> 32) & 0x7fffffff;
      double first = l13SinhFirst(t);
      double second = l13SinhSecond(t);
      boolean takesFirst = ix < L13_WORD;
      if ((ix == L13_WORD || ix == L13_WORD - 1) && bits(first) != bits(second)) {
        branchesDiffer++;
      }
      double kept = takesFirst ? first : second;
      double discarded = takesFirst ? second : first;
      if (Double.isFinite(kept) && Double.isInfinite(discarded)) {
        discardedInfinite++;
      }
      double sqrtKept = takesFirst ? t + 1.0 : Math.sqrt(t);
      double sqrtDiscarded = takesFirst ? Math.sqrt(t) : t + 1.0;
      if (!Double.isNaN(sqrtKept) && Double.isNaN(sqrtDiscarded)) {
        discardedNaN++;
      }
    }
    assertTrue(branchesDiffer > 100, "branches differ in bits at the compare: " + branchesDiffer);
    assertTrue(discardedInfinite > 100, "kept finite, discarded infinite: " + discardedInfinite);
    assertTrue(discardedNaN > 100, "kept not NaN, discarded NaN: " + discardedNaN);
  }

  /**
   * L13: the operand blend with one shared division is the C's branch on every lane, at every
   * width, including the lanes where the other branch's value is infinite.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l13SinhShapedBlendIsTheCsBranch(VectorWidth width) {
    Inputs.Pairs p = Inputs.cross(l13Xs(), l13Ts());
    Oracle.assertBinary("l13 sinh shape", width.species(),
        (x, t) -> l13SinhVector(x, t, L13_WORD), ProofsTest::l13SinhShape, p.x(), p.y());
  }

  /** L13: a discarded branch whose value is NaN does not reach the lane. */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l13DiscardedNaNDoesNotLeak(VectorWidth width) {
    Inputs.Pairs p = Inputs.cross(l13Xs(), l13Ts());
    Oracle.assertBinary("l13 sqrt shape", width.species(),
        (x, t) -> l13SqrtVector(x, t, L13_WORD), ProofsTest::l13SqrtShape, p.x(), p.y());
  }

  /** The sinh shape with H2 false: the shared division is by {@code t}, not {@code t+1}. */
  private static DoubleVector l13WrongOperand(DoubleVector x, DoubleVector t) {
    VectorMask<Double> below = l13Below(x, L13_WORD);
    DoubleVector q = t.blend(t.mul(t), below).div(t);
    return t.add(q).blend(t.mul(2.0).sub(q), below);
  }

  /** The sinh shape with H2 false: {@code 2.0*t - q} reassociated as {@code t + (t - q)}. */
  private static DoubleVector l13Reassociated(DoubleVector x, DoubleVector t) {
    VectorMask<Double> below = l13Below(x, L13_WORD);
    DoubleVector q = t.blend(t.mul(t), below).div(t.add(1.0));
    return t.add(q).blend(t.add(t.sub(q)), below);
  }

  /** A control must fail by the lanes differing, not by an empty or mismatched input. */
  private static void assertRefuted(org.junit.jupiter.api.function.Executable check) {
    AssertionFailedError e = assertThrows(AssertionFailedError.class, check);
    assertTrue(e.getMessage().contains(" differ"), e.getMessage());
  }

  /**
   * L13's controls: each way the lemma's hinges could be false fails the checks above. The
   * compare moved one word either way (H1) shows at the words next to 1.0's; the select as
   * arithmetic (H4) turns a discarded infinity or NaN into a NaN in the kept lane.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l13FalseHingesAreCaught(VectorWidth width) {
    Inputs.Pairs p = Inputs.cross(l13Xs(), l13Ts());
    var species = width.species();
    assertRefuted(() -> Oracle.assertBinary("l13 word + 1", species,
        (x, t) -> l13SinhVector(x, t, L13_WORD + 1), ProofsTest::l13SinhShape, p.x(), p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 word - 1", species,
        (x, t) -> l13SinhVector(x, t, L13_WORD - 1), ProofsTest::l13SinhShape, p.x(), p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 arithmetic", species,
        ProofsTest::l13SinhArithmetic, ProofsTest::l13SinhShape, p.x(), p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 sqrt word + 1",
        species, (x, t) -> l13SqrtVector(x, t, L13_WORD + 1), ProofsTest::l13SqrtShape, p.x(),
        p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 sqrt arithmetic",
        species, ProofsTest::l13SqrtArithmetic, ProofsTest::l13SqrtShape, p.x(), p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 wrong operand", species,
        ProofsTest::l13WrongOperand, ProofsTest::l13SinhShape, p.x(), p.y()));
    assertRefuted(() -> Oracle.assertBinary("l13 reassociated", species,
        ProofsTest::l13Reassociated, ProofsTest::l13SinhShape, p.x(), p.y()));
    // H3 can fail: an integer division on a discarded lane throws, a float one never does.
    var ints = Lanes.intSpecies(species);
    assertThrows(ArithmeticException.class,
        () -> IntVector.broadcast(ints, 1).div(IntVector.zero(ints)));
  }

  // L15: expm1's words in long lanes, as Varka emits them.

  /** L15: Expm1's thresholds of k are the C's literals, 56 (line 197) and 20 (line 203). */
  @Test
  void l15ThresholdsAreTheCs() {
    assertEquals(56, Expm1.K_FAR);
    assertEquals(20, Expm1.K_SPLIT);
  }

  /**
   * L15 (a), (b): for every k from -1100 to 1100 whose form reads a word, the long word is
   * the C's int word widened, and the double it heads is the one the C's form means, 1-2^-k for
   * {@code 2 <= k < 20} and 2^-k for {@code 20 <= k <= 56}, the C's literals; and at a k where
   * the int and the long shifts differ, k = 40, the lane's form reads the other word (H16).
   */
  @Test
  void l15LongWordsAreExpm1sInts() {
    // The far, k == 1, k == 0 and k == -1 lanes read t = one, whose word heads 1.0, for every k.
    assertEquals(bits(1.0), Lanes.fromHiBits(0x3ff00000));
    assertEquals(bits(1.0), 0x3ff00000L << 32);
    int read = 0;
    for (int k = -1100; k <= 1100; k++) {
      long kl = k;
      String at = "k = " + k;
      if (k >= 2 && k < 20) {
        int word = 0x3ff00000 - (0x200000 >> k);
        long longWord = 0x3ff00000L - (0x200000L >>> kl);
        assertEquals((long) word, longWord, at);
        assertEquals(bits(1.0 - Math.scalb(1.0, -k)), longWord << 32, at);
        assertEquals(Lanes.fromHiBits(word), longWord << 32, at);
        read++;
      } else if (k >= 20 && k <= 56) {
        int word = (0x3ff - k) << 20;
        long longWord = (0x3ffL - kl) << 20;
        assertEquals((long) word, longWord, at);
        assertEquals(bits(Math.scalb(1.0, -k)), longWord << 32, at);
        assertEquals(Lanes.fromHiBits(word), longWord << 32, at);
        read++;
      }
    }
    assertEquals(55, read);
    // k = 40, a lane of the high form, which does not read the mid word: an int shift takes the
    // count modulo 32 and a long one modulo 64, so the words differ there, and H16 is needed.
    assertNotEquals((long) (0x200000 >> 40), 0x200000L >>> 40L);
  }

  /**
   * L15 (d): the C's {@code __HI(y) += (k<<20)} is {@code yBits + ((long) k << 52)}: the low word
   * kept, no carry into the high word, and the high word the int sum modulo 2^32, the carry out
   * of bit 63 dropped. Over every k from -1100 to 1100 and high words that wrap either way.
   */
  @Test
  void l15ExponentAddIsTheCsHighWordAdd() {
    SplittableRandom random = new SplittableRandom(1500L);
    long[] ys = new long[1 << 10];
    int[] his = {0, 0x3fe00000, 0x3ff00000, 0x7fefffff, 0x7fffffff, 0x80000000, 0xbff00000,
        0xffffffff};
    int[] los = {0, 1, 0x7fffffff, 0x80000000, 0xffffffff};
    int n = 0;
    for (int hi : his) {
      for (int lo : los) {
        ys[n++] = ((long) hi << 32) | (lo & 0xffffffffL);
      }
    }
    while (n < ys.length) {
      ys[n++] = random.nextLong();
    }
    for (int k = -1100; k <= 1100; k++) {
      for (long y : ys) {
        int hi = (int) (y >>> 32);
        int lo = (int) y;
        long want = ((long) (hi + (k << 20)) << 32) | (lo & 0xffffffffL);
        assertEquals(want, y + ((long) k << 52), () -> "y = " + Long.toHexString(y));
      }
    }
  }

  /** The C's k for x on the lanes it reduces (lines 162 and 170), and 0 on the others (L10). */
  private static int l15K(double x) {
    int hx = (int) (bits(x) >>> 32) & 0x7fffffff;
    return hx > Expm1.HX_HALF_LN2 ? (int) (Expm1.INVLN2 * x + (x < 0 ? -0.5 : 0.5)) : 0;
  }

  /** A lane the C returns early from (lines 146-158 and 177), whose result Expm1 replaces. */
  private static boolean l15Rare(double x) {
    int hx = (int) (bits(x) >>> 32) & 0x7fffffff;
    return hx >= Expm1.HX_FILTER && !(x <= Expm1.O_THRESHOLD)
        || x < 0 && hx >= Expm1.HX_56_LN2 || hx < Expm1.HX_TINY;
  }

  /**
   * Inputs at every k the lanes kept can take, -56 to 1024 (L10's domain, its two ends checked
   * here), several per k, shuffled so that a vector mixes the forms of k.
   */
  private static double[] l15EveryK() {
    double lowest = -Math.nextDown(Lanes.fromHi(Expm1.HX_56_LN2));
    assertFalse(l15Rare(lowest));
    assertTrue(l15Rare(Math.nextDown(lowest)));
    assertEquals(-56, l15K(lowest));
    assertFalse(l15Rare(Expm1.O_THRESHOLD));
    assertTrue(l15Rare(Math.nextUp(Expm1.O_THRESHOLD)));
    assertEquals(1024, l15K(Expm1.O_THRESHOLD));
    // ln2 rounded; any value near it puts (k + d) * ln2 at k for these offsets d. At k = 0 the
    // offset 0 would give x = 0, a tiny lane, so that one input is 0.2 instead.
    double ln2 = 0x1.62e42fefa39efp-1;
    double[] offsets = {-0.49, -0.3, -0.1, 0.0, 0.1, 0.3, 0.49};
    double[] xs = new double[1081 * offsets.length + 2];
    int n = 0;
    xs[n++] = lowest;
    xs[n++] = Expm1.O_THRESHOLD;
    for (int k = -56; k <= 1024; k++) {
      for (double d : offsets) {
        double x = k == 0 && d == 0.0 ? 0.2 : (k + d) * ln2;
        xs[n++] = Math.min(Math.max(x, lowest), Expm1.O_THRESHOLD);
      }
    }
    boolean[] seen = new boolean[1081];
    for (double x : xs) {
      int k = l15K(x);
      assertFalse(l15Rare(x), Oracle.hex(x));
      assertTrue(k >= -56 && k <= 1024, Oracle.hex(x));
      seen[k + 56] = true;
    }
    for (int k = -56; k <= 1024; k++) {
      assertTrue(seen[k + 56], "no input at k = " + k);
    }
    SplittableRandom random = new SplittableRandom(1501L);
    for (int i = xs.length - 1; i > 0; i--) {
      int j = random.nextInt(i + 1);
      double swap = xs[i];
      xs[i] = xs[j];
      xs[j] = swap;
    }
    return xs;
  }

  /**
   * L15's H16 on Expm1's own masks: Expm1.expm1Blended, the body Varka's kernel emits, against
   * StrictMath by raw bits on every k from -56 to 1024, with the forms mixed within a vector. A
   * mask that kept a word on a lane whose form does not read it (the mid word at k = 40, the high
   * word on a far lane) fails here wherever that word differs from the lane's own. The int mid
   * word equals one's on a far lane with k mod 32 >= 22, so a mid word kept there would pass.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l15MasksKeepEachWordOnItsLanes(VectorWidth width) {
    Oracle.assertUnary("l15 expm1Blended", width.species(), x -> Expm1.expm1Blended(x, null),
        StrictMath::expm1, l15EveryK());
  }

  // L17: log10's words in long lanes, as Varka emits them.

  /** The C's k of e_log10.c's lines 80 and 84, hx the signed high word (line 81's if scaled). */
  private static int l17CK(int hx, int scaled) {
    return (hx >> 20) - 1023 - 54 * scaled;
  }

  /**
   * L17 (a), (b): a loop over every exponent field, 0 to 0x7ff, scaled and not, which is every
   * value K takes: the long K, I and y against the C's int k, i and I2D, K in [-1077, 1024]; a
   * scaled subnormal's field is 3 to 54; and a loop over every significand word for both I:
   * the long new high word against the C's, below 2^31.
   */
  @Test
  void l17LongWordsAreLog10sInts() {
    for (int field = 0; field <= 0x7ff; field++) {
      for (int scaled = 0; scaled < 2; scaled++) {
        int chx = field << 20;
        long hx = Integer.toUnsignedLong(chx);
        long k = (hx >>> 20) - 1023 - 54 * scaled;
        int ck = l17CK(chx, scaled);
        String at = "field " + field + ", scaled " + scaled;
        assertTrue(k >= -1077 && k <= 1024, at);
        assertEquals((long) ck, k, at);
        long i = k >>> 63;
        int ci = (int) (((long) ck & 0x80000000L) >>> 31);
        assertEquals((long) ci, i, at);
        double y = Double.longBitsToDouble(k + i + Log.DK_MAGIC_BITS) - Log.DK_MAGIC;
        assertEquals(bits((double) (ck + ci)), bits(y), at);
      }
    }
    // A scaled lane is a subnormal times 2^54: its field is 3 (2^-1020) to 54 (below 2^-968).
    assertEquals(3, (int) (bits(Double.MIN_VALUE * Log10.TWO54) >>> 52));
    assertEquals(54, (int) (bits(Math.nextDown(Double.MIN_NORMAL) * Log10.TWO54) >>> 52));
    // The exponent field is masked away in both words, so the significand and I are all that
    // the new high word reads.
    for (int m = 0; m <= 0xfffff; m++) {
      for (int ci = 0; ci < 2; ci++) {
        long i = ci;
        long word = (m & 0x000fffffL) | ((0x3ffL - i) << 20);
        int cword = (m & 0x000fffff) | ((0x3ff - ci) << 20);
        if (word != (long) cword || word < 0 || word >= 1L << 31) {
          assertEquals((long) cword, word, "m " + m + ", i " + i);
          assertTrue(word >= 0 && word < 1L << 31, "word " + Long.toHexString(word));
        }
      }
    }
  }

  /**
   * L17 (c): the signed long compares on the raw bits are the C's {@code hx >= 0x7ff00000} and
   * {@code hx < 0}, on every high word within 2^16 of the words where an answer changes or the
   * int wraps (0, 0x7ff00000, 0x7fffffff and 0x80000000), with five low words each, and on
   * 2^20 sampled patterns.
   */
  @Test
  void l17RareComparesAreTheCs() {
    long nonFinite = Lanes.fromHiBits(Log10.HX_NON_FINITE) - 1;
    long[] los = {0L, 1L, 0x7fff_ffffL, 0x8000_0000L, 0xffff_ffffL};
    SplittableRandom random = new SplittableRandom(1702L);
    int checked = 0;
    for (int edge : new int[] {0, Log10.HX_NON_FINITE, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
      for (int d = -(1 << 16); d <= 1 << 16; d++) {
        int h = edge + d;
        for (long lo : los) {
          long b = ((long) h << 32) | lo;
          assertEquals(h >= Log10.HX_NON_FINITE, b > nonFinite, Long.toHexString(b));
          assertEquals(h < 0, b < 0, Long.toHexString(b));
          checked++;
        }
      }
    }
    for (int n = 0; n < 1 << 20; n++) {
      long b = random.nextLong();
      int h = (int) (b >> 32);
      assertEquals(h >= Log10.HX_NON_FINITE, b > nonFinite, Long.toHexString(b));
      assertEquals(h < 0, b < 0, Long.toHexString(b));
    }
    assertEquals(4 * ((1 << 17) + 1) * los.length, checked);
  }

  /**
   * L17's H18, a witness and the oracle's own check, not a hinge test: StrictMath.log10 answers
   * every lane with the sign bit set with a NaN, or -inf for -0, as the C's early returns do. On
   * every one of those lanes the long K is not the C's k (the long field holds the sign bit, so
   * K is at least 1025, while the C's k is at most -1024), which shows H18 is needed; that holds
   * for every input, so it is not asserted. H18 is checked by l17NegativeLanesAreBlendedOver and
   * Varka's suite.
   */
  @Test
  void l17NegativeLanesAreAnsweredEarly() {
    for (double x : l17SignSet()) {
      double got = StrictMath.log10(x);
      assertTrue(x == 0.0 ? bits(got) == bits(Double.NEGATIVE_INFINITY) : Double.isNaN(got),
          Oracle.hex(x));
    }
  }

  /**
   * Patterns with the sign bit set: one at every exponent field, the specials, 2^16 sampled
   * patterns and 2^12 subnormals, each with its sign set.
   */
  private static double[] l17SignSet() {
    double[] xs = Inputs.concat(Inputs.specials(), Inputs.sampled(1700L, 1 << 16),
        Inputs.uniform(1701L, 1 << 12, 0.0, Double.MIN_NORMAL));
    double[] out = new double[0x800 + xs.length];
    for (int field = 0; field <= 0x7ff; field++) {
      long significand = field * 0x9e3779b97f4aL & 0xf_ffff_ffff_ffffL;
      out[field] = Double.longBitsToDouble(Long.MIN_VALUE | ((long) field << 52) | significand);
    }
    for (int j = 0; j < xs.length; j++) {
      out[0x800 + j] = Double.longBitsToDouble(bits(xs[j]) | Long.MIN_VALUE);
    }
    return out;
  }

  /**
   * L17's H18 on Log10's own masks: Log10.log10Blended, whose blends Varka's kernel emits in the
   * same order, against StrictMath by raw bits on the sign-set patterns, each beside its
   * positive twin so that a vector mixes rare and kept lanes. A kernel that kept a sign-set
   * lane's general form, its rare blend dropped or placed before the general one, fails here.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l17NegativeLanesAreBlendedOver(VectorWidth width) {
    double[] signSet = l17SignSet();
    double[] xs = new double[2 * signSet.length];
    for (int j = 0; j < signSet.length; j++) {
      xs[2 * j] = signSet[j];
      xs[2 * j + 1] = Math.abs(signSet[j]);
    }
    Oracle.assertUnary("l17 log10Blended", width.species(), x -> Log10.log10Blended(x, null),
        StrictMath::log10, xs);
  }

  // L18: log1p's signed compares and words in long lanes, as Varka emits them.

  /** The C's signed words of s_log1p.c that L18 (a) compares hx with, and the int range's ends. */
  private static final int[] L18_WORDS = {Log1p.HX_BELOW_SQRT2_M1, 1,
      Log1p.HX_NEGATIVE_K_ZERO + 1, Log1p.HX_NON_FINITE, Log1p.HX_HUGE, Integer.MIN_VALUE,
      Integer.MAX_VALUE};

  /** L18 (a)'s two long compares of the raw bits b against the C's int compares for h. */
  private static void l18AssertCompares(long b, int h) {
    int hx = (int) (b >> 32);
    String at = Long.toHexString(b) + ", h " + Integer.toHexString(h);
    assertEquals(hx < h, b < Lanes.fromHiBits(h), at);
    if (h != Integer.MIN_VALUE) {
      assertEquals(hx >= h, b > Lanes.fromHiBits(h) - 1, at);
    }
  }

  /**
   * L18 (a): the signed long compares on the raw bits are the C's int compares, for each of
   * s_log1p.c's words and the int range's ends, on every high word within 2^16 of that word
   * (the int wraps there for the ends), with five low words each, and on 2^20 sampled patterns
   * against every one of those words.
   */
  @Test
  void l18SignedComparesAreTheCs() {
    long[] los = {0L, 1L, 0x7fff_ffffL, 0x8000_0000L, 0xffff_ffffL};
    int checked = 0;
    for (int h : L18_WORDS) {
      for (int d = -(1 << 16); d <= 1 << 16; d++) {
        for (long lo : los) {
          l18AssertCompares(((long) (h + d) << 32) | lo, h);
          checked++;
        }
      }
    }
    assertEquals(L18_WORDS.length * ((1 << 17) + 1) * los.length, checked);
    SplittableRandom random = new SplittableRandom(1800L);
    for (int n = 0; n < 1 << 20; n++) {
      long b = random.nextLong();
      for (int h : L18_WORDS) {
        l18AssertCompares(b, h);
      }
    }
  }

  /**
   * L18 (b): a loop over every sign bit and exponent field of u's raw bits, 0 to 0xfff: the long
   * HU and K equal the C's hu and k exactly when the sign is clear (so a sign-set word, which H19
   * keeps out, fails), K lies in [-1023, 3073] on every pattern, and with the sign clear the
   * arithmetic restatements that K + 1 is the C's and K lies in [-53, 1024] from field 0x3ca, the
   * smallest u's (checked); on sampled lanes above -1, the C's control flow against the kernel's
   * blended words (H20), the line-126 lanes among them; and a loop over every significand word,
   * an integer identity since the mask drops the sign: the long masked word, its compare with
   * 0x6a09e, both ORed words, the quarter word and u's rebuilt bits against the C's ints.
   */
  @Test
  void l18LongWordsAreLog1psInts() {
    assertEquals(0x3ca, (int) (bits(1.0 + Math.nextUp(-1.0)) >>> 52));
    // Every sign bit and exponent field of u's raw bits, read as the kernel reads them (a logical
    // shift of the long bits) and as the C does (the signed int high word). The long words are the
    // C's exactly when the sign is clear, so a sign-set word read as the C's fails here.
    for (int top = 0; top <= 0xfff; top++) {
      long b = ((long) top << 52) | 0x5555_aaaaL;
      long hu = b >>> 32;
      int chu = (int) (b >> 32);
      long k = (hu >>> 20) - 1023;
      int ck = (chu >> 20) - 1023;
      boolean signClear = top < 0x800;
      String at = "sign and field " + Integer.toHexString(top);
      assertEquals(signClear, hu == (long) chu, at);
      assertEquals(signClear, k == (long) ck, at);
      assertEquals(signClear, hu < 1L << 31, at);
      // For every bit pattern, kept lane or not, K and K + 1 lie in [-1023, 3073] (L7's H11).
      assertTrue(k >= -1023 && k + 1 <= 3073, at);
      if (!signClear) {
        continue;
      }
      int field = top;
      assertEquals((long) (ck + 1), k + 1, at);
      if (field >= 0x3ca) {
        assertTrue(k >= -53 && k <= 1024, at);
      }
      if (field >= 0x3ca && field < 0x7ff) {
        assertTrue(k + 1 <= 1024, at);
      }
    }
    // Field 0x7ff takes line 146's k += 1 only for a NaN u: +inf's masked word is 0, below
    // 0x6a09e, and the lowest masked word that takes it is a NaN's.
    assertTrue((bits(Double.POSITIVE_INFINITY) >>> 32 & 0x000fffffL) < Log1p.HU_SQRT2);
    assertTrue(Double.isNaN(Double.longBitsToDouble((0x7ff00000L | Log1p.HU_SQRT2) << 32)));
    // On real lanes above -1, the C's control flow (l18CWords) against the kernel's long words
    // with its blends (l18KernelWords): the final k and hu agree on every lane the C does not
    // answer early, the line-126 lanes among them, and where lines 129-150 run, u's sign is
    // clear, HU is the C's hu and K is in [-53, 1024].
    double[] kept = Inputs.concat(new double[] {Math.nextUp(-1.0), -0.5, -0.3, -0.25, -0x1p-25,
        -0x1p-30, -0x1p-60, 0.0, 0x1p-60, 0x1p-30, 0x1p-29, 0x1p-25, 0.25, 0.4, 0.5,
        Math.nextDown(0x1p53), 0x1p53, Double.MAX_VALUE, Double.POSITIVE_INFINITY},
        Inputs.sampled(1802L, 1 << 16), Inputs.uniform(1803L, 1 << 16, -1.0, 4.0),
        Inputs.uniform(1804L, 1 << 14, -0.3, 0.42));
    int reduced = 0;
    int kZero = 0;
    int early = 0;
    for (double x : kept) {
      if (!(x > -1.0)) {
        continue;
      }
      String at = Oracle.hex(x);
      int[] c = l18CWords(x);
      if (c == null) {
        early++;
        continue;
      }
      long[] kernel = l18KernelWords(x);
      assertEquals((long) c[0], kernel[0], at);
      assertEquals((long) c[1], kernel[1], at);
      if (c[2] == 0) {
        kZero++;
        continue;
      }
      double u = x >= 0x1p53 ? x : 1.0 + x;
      long hu = bits(u) >>> 32;
      assertTrue(hu < 1L << 31 && hu == (long) (int) (bits(u) >> 32), at);
      assertTrue(kernel[0] >= -53 && kernel[0] <= 1024, at);
      reduced++;
    }
    assertTrue(reduced > 1 << 15, "reduced lanes " + reduced);
    assertTrue(kZero > 1 << 14, "k = 0 lanes " + kZero);
    assertTrue(early > 0, "early lanes " + early);
    // The exponent field is masked away, so the significand word is all the rest reads; the
    // low word of u is 0x5555aaaa here, any word, since the C's __HI(u) = w leaves it.
    long uLow = 0x5555_aaaaL;
    for (int m = 0; m <= 0xfffff; m++) {
      int chu = 0x3ff00000 | m;
      long hu = Integer.toUnsignedLong(chu);
      int chum = chu & 0x000fffff;
      long hum = hu & 0x000fffffL;
      String at = "m " + Integer.toHexString(m);
      assertEquals((long) chum, hum, at);
      assertEquals(chum < Log1p.HU_SQRT2, hum < Log1p.HU_SQRT2, at);
      for (int cOr : new int[] {0x3ff00000, 0x3fe00000}) {
        int cword = chum | cOr;
        long word = hum | cOr;
        assertEquals((long) cword, word, at);
        assertTrue(word >= 0 && word < 1L << 31, at);
        long rebuilt = (uLow & 0xffff_ffffL) | (word << 32);
        assertEquals(((long) cword << 32) | uLow, rebuilt, at);
      }
      assertEquals((long) ((0x00100000 - chum) >> 2), (0x00100000L - hum) >>> 2, at);
    }
  }

  /**
   * s_log1p.c's k and hu as they stand after line 149 for a lane with x > -1, by the C's control
   * flow on int words: null for a lane answered early (|x| < 2^-29 at lines 118-123, or line
   * 128's non-finite x); k = 0 and hu = 1 on line 126's lanes, which skip lines 129-150; and
   * lines 129-149 otherwise. The third word is 1 where lines 129-150 ran.
   */
  private static int[] l18CWords(double x) {
    int hx = (int) (bits(x) >> 32);
    int ax = hx & 0x7fffffff;
    int k = 1;
    int hu = 0;
    if (hx < Log1p.HX_BELOW_SQRT2_M1) {
      if (ax < Log1p.AX_TINY) {
        return null;
      }
      if (hx > 0 || hx <= Log1p.HX_NEGATIVE_K_ZERO) {
        k = 0;
        hu = 1;
      }
    }
    if (hx >= Log1p.HX_NON_FINITE) {
      return null;
    }
    if (k == 0) {
      return new int[] {k, hu, 0};
    }
    double u = hx < Log1p.HX_HUGE ? 1.0 + x : x;
    hu = (int) (bits(u) >> 32);
    k = (hu >> 20) - 1023;
    hu &= 0x000fffff;
    if (hu >= Log1p.HU_SQRT2) {
      k += 1;
      hu = (0x00100000 - hu) >> 2;
    }
    return new int[] {k, hu, 1};
  }

  /**
   * L18 (b)'s long K and hu as Varka's kernel computes them on every lane, the words of u read by
   * logical shifts of the raw bits, with line 126's k = 0 and hu = 1 blended over them (H20),
   * as VarkaMathPort.log1p and Log1p.log1pBlended do.
   */
  private static long[] l18KernelWords(double x) {
    return l18KernelWords(x, true);
  }

  /**
   * {@link #l18KernelWords(double)}, or with {@code blendLine126} false the same words without
   * line 126's two blends: a kernel that broke H20 by keeping the words computed from u on line
   * 126's lanes.
   */
  private static long[] l18KernelWords(double x, boolean blendLine126) {
    long b = bits(x);
    boolean below = b < Lanes.fromHiBits(Log1p.HX_BELOW_SQRT2_M1);
    boolean kZeroPath = below && (b > Lanes.fromHiBits(1) - 1
        || b < Lanes.fromHiBits(Log1p.HX_NEGATIVE_K_ZERO + 1));
    boolean huge = b > Lanes.fromHiBits(Log1p.HX_HUGE) - 1;
    double u = huge ? x : 1.0 + x;
    long hu = bits(u) >>> 32;
    long k = (hu >>> 20) - 1023;
    long hum = hu & 0x000fffffL;
    boolean halve = hum >= Log1p.HU_SQRT2;
    k = halve ? k + 1 : k;
    long huQuarter = halve ? (0x00100000L - hum) >>> 2 : hum;
    boolean blend = blendLine126 && kZeroPath;
    k = blend ? 0 : k;
    long huFinal = blend ? 1 : huQuarter;
    return new long[] {k, huFinal};
  }

  /** s_log1p.c's lines 152-164 from the words k, f, hu and c, in scalar Java. */
  private static double l18Finish(long k, double f, long hu, double c) {
    double hfsq = 0.5 * f * f;
    if (hu == 0) {
      if (f == Log1p.ZERO) {
        return k == 0 ? Log1p.ZERO : k * Log1p.LN2_HI + (c + k * Log1p.LN2_LO);
      }
      double r = hfsq * (1.0 - Log1p.TWO_THIRDS * f);
      return k == 0 ? f - r : k * Log1p.LN2_HI - ((r - (k * Log1p.LN2_LO + c)) - f);
    }
    double s = f / (2.0 + f);
    double z = s * s;
    double r = z * (Log1p.LP1 + z * (Log1p.LP2 + z * (Log1p.LP3 + z * (Log1p.LP4 + z * (Log1p.LP5
        + z * (Log1p.LP6 + z * Log1p.LP7))))));
    return k == 0 ? f - (hfsq - s * (hfsq + r))
        : k * Log1p.LN2_HI - ((hfsq - (s * (hfsq + r) + (k * Log1p.LN2_LO + c))) - f);
  }

  /**
   * Line-126 lanes where a kernel that kept the words computed from u, H20 broken, gives a result
   * other than the C's: k = 0 and hu = 0 there, so the lane takes the hu == 0 short path of lines
   * 153-158 with f = x, one ulp off StrictMath.log1p.
   */
  private static final double[] L18_LINE126_WITNESSES = {
      Double.longBitsToDouble(0x3ea5a84a_dfba2358L), Double.longBitsToDouble(0xbeaa4106_df3cfdd0L)};

  /** StrictMath.log1p's bits at each witness, then the bits of the kernel that kept the words. */
  private static final long[][] L18_LINE126_RESULTS = {
      {0x3ea5a84a_6a776be2L, 0x3ea5a84a_6a776be3L}, {0xbeaa4107_8b8e7e2aL, 0xbeaa4107_8b8e7e29L}};

  /**
   * L18's H20 is needed (a witness, not the hinge test, which is l18LongWordsAreLog1psInts's
   * sampled loop): on line 126's lanes the C's k = 0, f = x and hu = 1 through lines 152-164
   * give StrictMath.log1p's bits (checked on the witnesses, 2^-25 and 2^12 sampled lanes of the
   * band), as do the C's words of lines 129-150 on L12's rows, which take the short path with
   * k = 1 and k = -1, and on the lanes of 2^13 sampled inputs that reach those lines, so the
   * finish is the C's on both of its paths; a kernel that blends f = x but keeps the computed k
   * and hu (l18KernelWords without line 126's blends) has k = 0 and hu = 0 at 2^-25 and at
   * each witness, so it takes the short path, and at each witness, one of each sign, its result
   * is one ulp off StrictMath's. At 2^-25 the rerouted lane happens to give the same bits.
   */
  @Test
  void l18KeptWordsOnLine126LanesAreNotTheCs() {
    double[] band = Inputs.concat(L18_LINE126_WITNESSES, new double[] {0x1p-25},
        Inputs.uniform(1805L, 1 << 12, -0.29, 0.41));
    int line126 = 0;
    for (double x : band) {
      int[] c = l18CWords(x);
      if (c == null || c[2] != 0) {
        continue;
      }
      assertEquals(bits(StrictMath.log1p(x)), bits(l18Finish(c[0], x, c[1], 0.0)), Oracle.hex(x));
      line126++;
    }
    assertTrue(line126 > 1 << 11, "line-126 lanes " + line126);
    // The same finish from the C's lines 129-150 words, on L12's rows (the short path with k = 1
    // and k = -1) and sampled lanes that reach lines 129-150 (mostly the general path).
    int shortPath = 0;
    double[] reduced = Inputs.concat(Inputs.uniform(1807L, 1 << 12, -0.99, 8.0),
        Inputs.sampled(1808L, 1 << 12));
    double[] rows = new double[Log1pTest.SHORT_PATH_WITNESS_BITS.length];
    for (int j = 0; j < rows.length; j++) {
      rows[j] = Double.longBitsToDouble(Log1pTest.SHORT_PATH_WITNESS_BITS[j]);
    }
    for (double x : Inputs.concat(rows, reduced)) {
      int[] c = x > -1.0 ? l18CWords(x) : null;
      if (c == null || c[2] != 1) {
        continue;
      }
      double u = x >= 0x1p53 ? x : 1.0 + x;
      // Lines 133-135 (c from line 133's k, before line 146) and 140; then 142-150.
      int k133 = (int) (bits(u) >>> 52) - 1023;
      double cc = x >= 0x1p53 ? 0.0 : (k133 > 0 ? 1.0 - (u - x) : x - (u - 1.0)) / u;
      long hum = bits(u) >>> 32 & 0x000fffffL;
      long word = hum < Log1p.HU_SQRT2 ? hum | 0x3ff00000L : hum | 0x3fe00000L;
      double f = Double.longBitsToDouble(word << 32 | (bits(u) & 0xffff_ffffL)) - 1.0;
      assertEquals(bits(StrictMath.log1p(x)), bits(l18Finish(c[0], f, c[1], cc)), Oracle.hex(x));
      shortPath += c[1] == 0 ? 1 : 0;
    }
    assertTrue(shortPath >= rows.length, "short-path lanes " + shortPath);
    for (double x : Inputs.concat(L18_LINE126_WITNESSES, new double[] {0x1p-25})) {
      String at = Oracle.hex(x);
      assertArrayEquals(new int[] {0, 1, 0}, l18CWords(x), at);
      long[] kept = l18KernelWords(x, false);
      assertEquals(0L, kept[0], at);
      assertEquals(0L, kept[1], at);
      long strict = bits(StrictMath.log1p(x));
      long got = bits(l18Finish(kept[0], x, kept[1], 0.0));
      assertEquals(x == 0x1p-25 ? 0L : 1L, Math.abs(got - strict), at);
    }
    for (int j = 0; j < L18_LINE126_WITNESSES.length; j++) {
      double x = L18_LINE126_WITNESSES[j];
      long[] kept = l18KernelWords(x, false);
      assertEquals(L18_LINE126_RESULTS[j][0], bits(StrictMath.log1p(x)), Oracle.hex(x));
      assertEquals(L18_LINE126_RESULTS[j][1], bits(l18Finish(kept[0], x, kept[1], 0.0)),
          Oracle.hex(x));
    }
  }

  /**
   * L18's H20 witnesses, their neighbours and 2^-25, each at every position of a block of the
   * widest vector's lanes filled with 0.25 (a line-126 lane), through every arm of Log1p at every
   * width, unmasked and masked, against StrictMath.log1p by raw bits. The finish arm, the public
   * one, cannot see a dropped hu = 1 blend: the lane gets hu == 0, joins the rare mask and is
   * finished by StrictMath.log1p, as for L12's fold; the blended and guarded arms see it.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l18Line126WitnessesThroughEveryArm(VectorWidth width) {
    double[] inputs = new double[3 * L18_LINE126_WITNESSES.length + 1];
    int n = 0;
    for (double w : L18_LINE126_WITNESSES) {
      inputs[n++] = Math.nextDown(w);
      inputs[n++] = w;
      inputs[n++] = Math.nextUp(w);
    }
    inputs[n] = 0x1p-25;
    int g = Math.max(8, DoubleVector.SPECIES_MAX.length());
    double[] xs = new double[inputs.length * g * g];
    Arrays.fill(xs, 0.25);
    for (int i = 0; i < inputs.length; i++) {
      for (int at = 0; at < g; at++) {
        xs[(i * g + at) * g + at] = inputs[i];
      }
    }
    long seed = 1806L + width.ordinal();
    Log1pTest.ARMS.forEach((name, arm) -> Oracle.assertUnary("l18 line 126 " + name,
        width.species(), x -> arm.apply(x, null), StrictMath::log1p, xs));
    for (var arm : Log1pTest.ARMS.entrySet()) {
      Oracle.assertUnaryMasked("l18 line 126 " + arm.getKey(), width.species(), arm.getValue(),
          StrictMath::log1p, xs, seed++);
    }
  }

  /**
   * Lanes with !(x > -1): one pattern at every exponent field from 0x3ff up with the sign set,
   * -1 and 64 neighbours below it, the specials and 2^16 sampled patterns that are not above
   * -1, and NaNs of both signs with several payloads.
   */
  private static double[] l18EarlySet() {
    double[] pool = Inputs.concat(Inputs.specials(), Inputs.sampled(1801L, 1 << 16));
    double[] out = new double[(0x800 - 0x3ff) + 65 + pool.length + 8];
    int n = 0;
    for (int field = 0x3ff; field <= 0x7ff; field++) {
      long significand = field * 0x9e3779b97f4aL & 0xf_ffff_ffff_ffffL;
      out[n++] = Double.longBitsToDouble(Long.MIN_VALUE | ((long) field << 52) | significand);
    }
    for (int j = 0; j <= 64; j++) {
      out[n++] = Double.longBitsToDouble(bits(-1.0) + j);
    }
    for (double x : pool) {
      if (!(x > -1.0)) {
        out[n++] = x;
      }
    }
    for (long nan : new long[] {0x7ff8000000000000L, 0xfff8000000000000L, 0x7ff0000000000001L,
        0xfff0000000000001L, 0x7ff800000000beefL, 0xfff800000000beefL, 0x7fffffffffffffffL,
        0xffffffffffffffffL}) {
      out[n++] = Double.longBitsToDouble(nan);
    }
    return Arrays.copyOf(out, n);
  }

  /**
   * L18's H19: every lane with !(x > -1) meets the C's early-return test, line 114's (hx below
   * 0x3FDA827A and ax at least 0x3ff00000) or line 128's (hx at least 0x7ff00000), so this fails
   * if such a lane reached the reduction; and StrictMath.log1p answers it -inf at -1 and a NaN
   * elsewhere, the answers the kernel blends. And on every lane of the set below -1 that is no
   * NaN, u is negative and the long HU is not the C's hu widened, so H19 is needed.
   */
  @Test
  void l18EarlyLanesAreAnsweredEarly() {
    int below = 0;
    for (double x : l18EarlySet()) {
      assertFalse(x > -1.0, Oracle.hex(x));
      int hx = (int) (bits(x) >> 32);
      int ax = hx & 0x7fffffff;
      assertTrue((hx < Log1p.HX_BELOW_SQRT2_M1 && ax >= Log1p.AX_MINUS_ONE)
          || hx >= Log1p.HX_NON_FINITE, Oracle.hex(x));
      double got = StrictMath.log1p(x);
      assertTrue(x == -1.0 ? bits(got) == bits(Double.NEGATIVE_INFINITY) : Double.isNaN(got),
          Oracle.hex(x));
      if (x < -1.0) {
        double u = 1.0 + x;
        long hu = bits(u) >>> 32;
        int chu = (int) (bits(u) >> 32);
        assertTrue(u < 0.0 && hu >= 1L << 31 && hu != (long) chu, Oracle.hex(x));
        below++;
      }
    }
    assertTrue(below > 0x400);
  }

  /**
   * L18's H19 on Log1p's own masks: Log1p.log1pBlended, whose blends Varka's kernel emits in the
   * same order, against StrictMath by raw bits on the early set, each lane beside a kept twin
   * above -1 (its magnitude, or 0.25 for a NaN or -inf, whose magnitude +inf is answered early
   * too), so that a vector mixes early and kept lanes. A
   * kernel that kept an early lane's general form, its blend dropped or placed before the
   * general one, fails here.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l18EarlyLanesAreBlendedOver(VectorWidth width) {
    double[] early = l18EarlySet();
    double[] xs = new double[2 * early.length];
    for (int j = 0; j < early.length; j++) {
      xs[2 * j] = early[j];
      xs[2 * j + 1] = Double.isFinite(early[j]) ? Math.abs(early[j]) : 0.25;
    }
    Oracle.assertUnary("l18 log1pBlended", width.species(), x -> Log1p.log1pBlended(x, null),
        StrictMath::log1p, xs);
  }

  // L24: sinh's and cosh's ranges from 22 up in the vector, and the non-finite lanes' forms.

  /** The word pair of o_threshold's neighbourhood: e_sinh.c line 74 and e_cosh.c lines 80-81. */
  private static final int L24_HI = 0x408633ce;
  private static final int L24_LO = 0x8fb9f87d;
  private static final long L24_BITS = ((long) L24_HI << 32) | (L24_LO & 0xffff_ffffL);

  /** The C's two-word test, with {@code lx} compared as the C does, as an {@code unsigned}. */
  private static boolean l24CWindow(double x) {
    int ix = (int) (bits(x) >>> 32) & 0x7fffffff;
    int lx = (int) bits(x);
    return ix < L24_HI || (ix == L24_HI && Integer.compareUnsigned(lx, L24_LO) <= 0);
  }

  /**
   * The false hinge as a vector compare on the two int halves held in long lanes: {@code ix} the
   * high word with the sign cleared, and {@code lx} the low word sign-extended (shifted up 32 and
   * back arithmetically), so that {@code lx <= 0x8fb9f87d} is the compare of a signed {@code int}.
   */
  private static VectorMask<Long> l24SignedLxWindow(DoubleVector x) {
    LongVector bits = Lanes.bits(x);
    LongVector ix = bits.lanewise(VectorOperators.LSHR, 32).and(0x7fffffffL);
    LongVector lx = bits.lanewise(VectorOperators.LSHL, 32).lanewise(VectorOperators.ASHR, 32);
    return ix.compare(VectorOperators.LT, L24_HI)
        .or(ix.compare(VectorOperators.EQ, L24_HI).and(lx.compare(VectorOperators.LE, L24_LO)));
  }

  /** The 64 doubles each side of three boundaries of the window's words, both signs. */
  private static double[] l24WindowInputs() {
    double[] boundaries = {
        Double.longBitsToDouble(L24_BITS),
        Double.longBitsToDouble((long) L24_HI << 32),
        Double.longBitsToDouble((long) (L24_HI + 1) << 32)
    };
    double[] xs = new double[0];
    for (double boundary : boundaries) {
      xs = Inputs.concat(xs, l24BothSigns(Inputs.around(boundary, 64)));
    }
    return xs;
  }

  /** {@code xs}, then {@code xs} negated. */
  private static double[] l24BothSigns(double[] xs) {
    double[] negated = new double[xs.length];
    for (int i = 0; i < xs.length; i++) {
      negated[i] = -xs[i];
    }
    return Inputs.concat(xs, negated);
  }

  /**
   * L24 (a): the C's two-word test is one signed compare of {@code |x|}'s 64 bits with {@code
   * 0x408633CE_8FB9F87D}, on the doubles each side of that word, of {@code 0x408633CE_00000000}
   * and of {@code 0x408633CF_00000000}, both signs, at every width. In the same loop, the false
   * hinge's control: the vector compare with {@code lx} signed ({@link #l24SignedLxWindow})
   * disagrees with the C's test exactly at {@code ix == 0x408633ce} with {@code lx} below {@code
   * 2^31}, and on at least one lane, so this check would fail for that form.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l24WindowIsOneCompare(VectorWidth width) {
    var species = width.species();
    double[] inputs = l24WindowInputs();
    int lanes = species.length();
    // Padded with the last input to whole vectors, so no input is left out.
    double[] xs = Arrays.copyOf(inputs, (inputs.length + lanes - 1) / lanes * lanes);
    Arrays.fill(xs, inputs.length, xs.length, inputs[inputs.length - 1]);
    int inside = 0;
    int outside = 0;
    int signedDiffers = 0;
    for (int base = 0; base < xs.length; base += lanes) {
      DoubleVector x = DoubleVector.fromArray(species, xs, base);
      boolean[] mask = Lanes.absBits(Lanes.bits(x)).compare(VectorOperators.LE, L24_BITS)
          .toArray();
      boolean[] signed = l24SignedLxWindow(x).toArray();
      for (int i = 0; i < lanes; i++) {
        double xi = xs[base + i];
        boolean c = l24CWindow(xi);
        assertEquals(c, mask[i], Oracle.hex(xi));
        if (mask[i]) {
          inside++;
        } else {
          outside++;
        }
        int ix = (int) (bits(xi) >>> 32) & 0x7fffffff;
        int lx = (int) bits(xi);
        // Every lx below 2^31 is inside for the C and outside for the signed form.
        assertEquals(ix == L24_HI && lx >= 0, signed[i] != c, Oracle.hex(xi));
        if (signed[i] != c) {
          signedDiffers++;
        }
      }
    }
    assertTrue(inside > 100 && outside > 100, "inside " + inside + ", outside " + outside);
    assertTrue(signedDiffers > 0, "the signed-lx form agrees with the C on every lane");
    // The edges themselves, through the vector compare: the last double inside and the first
    // outside, both signs, in every lane.
    for (double sign : new double[] {1.0, -1.0}) {
      for (long edge : new long[] {L24_BITS, L24_BITS + 1}) {
        DoubleVector x = DoubleVector.broadcast(species, sign * Double.longBitsToDouble(edge));
        VectorMask<Long> mask = Lanes.absBits(Lanes.bits(x)).compare(VectorOperators.LE, L24_BITS);
        assertEquals(edge == L24_BITS, mask.allTrue());
        assertEquals(edge != L24_BITS, mask.not().allTrue());
      }
    }
  }

  /** e_sinh.c line 70's and e_cosh.c line 76's split: {@code ix < 0x40862E42}. */
  private static final int L24_SPLIT = 0x40862e42;
  /** {@code |x| = 22}: e_sinh.c line 61 and e_cosh.c line 70, {@code ix < 0x40360000}. */
  private static final int L24_HX_22 = 0x40360000;
  /** {@code 0.5*ln2}: e_cosh.c line 62, {@code ix < 0x3fd62e43}. */
  private static final int L24_HX_HALF_LN2 = 0x3fd62e43;

  /**
   * L24 (b)'s operand blend: {@code fabs(x)} on the lanes whose high word is below {@code split}
   * and {@code half*fabs(x)} from it ({@code fabs(x)} there too when {@code halved} is false),
   * and the mask, both as Varka emits them: one compare of {@code |x|}'s bits.
   */
  private static DoubleVector l24Operand(DoubleVector ax, VectorMask<Double> below,
      boolean halved) {
    return ax.mul(halved ? 0.5 : 1.0).blend(ax, below);
  }

  /**
   * sinh from 22 to the window's end as one {@code exp}: below {@code split} the C's line 70,
   * {@code h*exp(fabs(x))}; from it lines 75-77, {@code w = exp(0.5*fabs(x)); t = h*w; t*w}.
   * {@code split = L24_SPLIT} and {@code halved} is the C; the others are planted false hinges.
   */
  private static DoubleVector l24SinhFrom22(DoubleVector x, int split, boolean halved) {
    var species = x.species();
    DoubleVector ax = x.abs();
    VectorMask<Double> below = Lanes.hiBelow(ax, split);
    DoubleVector w = VFdlibm.exp(l24Operand(ax, below, halved));
    VectorMask<Double> negative = Lanes.bits(x).compare(VectorOperators.LT, 0L).cast(species);
    DoubleVector h = DoubleVector.broadcast(species, 0.5)
        .blend(DoubleVector.broadcast(species, -0.5), negative);
    DoubleVector t = h.mul(w);
    return t.mul(w).blend(t, below);
  }

  /**
   * cosh from {@code 0.5*ln2} to the window's end as one {@code exp}: below 22 the C's line 71-72,
   * {@code t = exp(fabs(x)); half*t+half/t}; below {@code split} line 76, {@code
   * half*exp(fabs(x))}; from it lines 82-84, {@code w = exp(half*fabs(x)); t = half*w; t*w}.
   */
  private static DoubleVector l24CoshFromHalfLn2(DoubleVector x, int split, boolean halved) {
    var species = x.species();
    DoubleVector ax = x.abs();
    VectorMask<Double> below = Lanes.hiBelow(ax, split);
    DoubleVector w = VFdlibm.exp(l24Operand(ax, below, halved));
    DoubleVector half = DoubleVector.broadcast(species, 0.5);
    DoubleVector t = half.mul(w);
    DoubleVector near = t.add(half.div(w));
    return t.mul(w).blend(t, below).blend(near, Lanes.hiBelow(ax, L24_HX_22));
  }

  /**
   * The lanes on which the C's sinh (from 22) or cosh (from {@code 0.5*ln2}) calls {@code exp},
   * both signs: the words where the forms change (22, the split, {@code exp}'s overflow at {@code
   * 0x40862E42_FEFA39EF}, the split word's last doubles, the window's end) and a spread between.
   */
  private static double[] l24ExpLanes(int fromHi) {
    long from = Lanes.fromHiBits(fromHi);
    double[] xs = Inputs.concat(
        Inputs.around(Lanes.fromHi(fromHi), 64),
        Inputs.around(Lanes.fromHi(L24_HX_22), 64),
        Inputs.around(Lanes.fromHi(L24_SPLIT), 64),
        Inputs.around(Double.longBitsToDouble(0x40862E42_FEFA39EFL), 64),
        Inputs.around(Lanes.fromHi(L24_SPLIT + 1), 64),
        Inputs.around(Double.longBitsToDouble(L24_BITS), 64),
        Inputs.uniform(24_000L + fromHi, 1 << 12, Double.longBitsToDouble(from),
            Double.longBitsToDouble(L24_BITS)));
    double[] kept = Arrays.stream(xs).filter(x -> bits(x) >= from && bits(x) <= L24_BITS)
        .toArray();
    return l24BothSigns(kept);
  }

  /**
   * L24 (b): one {@code exp} on the operand blend under {@code ix < 0x40862E42}, then the C's
   * operations, is {@code StrictMath.sinh} from 22 and {@code StrictMath.cosh} from {@code
   * 0.5*ln2} to the window's end, by raw bits at every width. Its false hinges are caught: the
   * compare as {@code ix <= 0x40862E42} (the split moved one word up), and the operand's {@code
   * 0.5} dropped, each fail by lanes differing.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l24OneExpIsTheCs(VectorWidth width) {
    var species = width.species();
    double[] sinhLanes = l24ExpLanes(L24_HX_22);
    double[] coshLanes = l24ExpLanes(L24_HX_HALF_LN2);
    Oracle.assertUnary("l24 sinh one exp", species, x -> l24SinhFrom22(x, L24_SPLIT, true),
        StrictMath::sinh, sinhLanes);
    Oracle.assertUnary("l24 cosh one exp", species, x -> l24CoshFromHalfLn2(x, L24_SPLIT, true),
        StrictMath::cosh, coshLanes);
    assertRefuted(() -> Oracle.assertUnary("l24 sinh <=", species,
        x -> l24SinhFrom22(x, L24_SPLIT + 1, true), StrictMath::sinh, sinhLanes));
    assertRefuted(() -> Oracle.assertUnary("l24 cosh <=", species,
        x -> l24CoshFromHalfLn2(x, L24_SPLIT + 1, true), StrictMath::cosh, coshLanes));
    assertRefuted(() -> Oracle.assertUnary("l24 sinh no 0.5", species,
        x -> l24SinhFrom22(x, L24_SPLIT, false), StrictMath::sinh, sinhLanes));
    assertRefuted(() -> Oracle.assertUnary("l24 cosh no 0.5", species,
        x -> l24CoshFromHalfLn2(x, L24_SPLIT, false), StrictMath::cosh, coshLanes));
  }

  /**
   * The eight NaN bit patterns of Varka's fixed vectors, then the two infinities: the C's
   * non-finite lanes.
   */
  private static final long[] L24_NONFINITE = {
      0x7ff8000000000000L, 0xfff8000000000000L, 0x7ff8000000000001L, 0xfff800000000beefL,
      0x7ff0000000000001L, 0xfff0000000000001L, 0x7fffffffffffffffL, 0xffffffffffffffffL,
      0x7ff0000000000000L, 0xfff0000000000000L
  };

  /** The ten patterns rotated by 0 to 9, 8 times over: each pattern in each lane position. */
  static double[] l24NonFiniteInputs() {
    int count = L24_NONFINITE.length;
    double[] xs = new double[8 * count * count];
    int n = 0;
    for (int repeat = 0; repeat < 8; repeat++) {
      for (int rotation = 0; rotation < count; rotation++) {
        for (int i = 0; i < count; i++) {
          xs[n++] = Double.longBitsToDouble(L24_NONFINITE[(i + rotation) % count]);
        }
      }
    }
    return xs;
  }

  /**
   * Fails unless each of the ten patterns sits at least once in each lane of a {@code lanes}-lane
   * vector, as {@code Oracle} reads {@code xs}: input {@code k} in lane {@code k % lanes}.
   */
  static void l24AssertEveryPatternInEveryLane(double[] xs, int lanes) {
    boolean[][] seen = new boolean[L24_NONFINITE.length][lanes];
    for (int k = 0; k < xs.length; k++) {
      long b = bits(xs[k]);
      int pattern = 0;
      while (L24_NONFINITE[pattern] != b) {
        pattern++;
      }
      seen[pattern][k % lanes] = true;
    }
    for (int pattern = 0; pattern < seen.length; pattern++) {
      for (int lane = 0; lane < lanes; lane++) {
        assertTrue(seen[pattern][lane], String.format("pattern %016x is never in lane %d of %d",
            L24_NONFINITE[pattern], lane, lanes));
      }
    }
  }

  /**
   * L24 (c), observed, in this JVM: the vector forms of the non-finite lanes ({@link L24NanLanes})
   * return the bits {@code StrictMath} returns, over the eight NaN patterns and the two
   * infinities, each in every lane position (asserted), at every width. In which tier the forms
   * ran here is not checked; {@link #l24NanLanesInEveryJitMode} checks that.
   */
  @ParameterizedTest
  @EnumSource(VectorWidth.class)
  void l24NanLanesOfTheVectorForms(VectorWidth width) {
    var species = width.species();
    double[] xs = l24NonFiniteInputs();
    l24AssertEveryPatternInEveryLane(xs, species.length());
    L24NanLanes.check(species, xs);
  }

  /**
   * L24 (c) in a JVM per JIT mode and per width the host has, as {@link
   * HypotTest#nanLanesAreStrictMathInEveryJitMode} runs hypot's: in the compiled modes the child
   * makes 15,000 unchecked calls of each form under {@code -Xbatch} first, and its compile log
   * must show each form's method compiled at the mode's tier, and not thrown away, before and
   * through the checked pass; interpreted, one checked pass and no warm-up. The parent's width
   * options go to the children. Which instructions C2 emitted for the forms is not checked.
   */
  @ParameterizedTest
  @EnumSource(HypotTest.JitMode.class)
  void l24NanLanesInEveryJitMode(HypotTest.JitMode mode) throws Exception {
    java.util.List<String> options = new java.util.ArrayList<>(
        java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .filter(a -> a.startsWith("-XX:MaxVectorSize=") || a.startsWith("-XX:UseAVX="))
            .toList());
    boolean interpreted = mode == HypotTest.JitMode.INTERPRETER;
    if (!interpreted) {
      options.addAll(java.util.List.of("-Xbatch", "-XX:+PrintCompilation"));
    }
    int preferred = DoubleVector.SPECIES_PREFERRED.vectorBitSize();
    for (int bits = 128; bits <= preferred; bits *= 2) {
      String text = HypotTest.runInJvm(L24NanLanes.class, "l24 NaN lanes, " + bits + " bits",
          mode, options, java.util.List.of(interpreted ? "0" : "15000", Integer.toString(bits)));
      HypotTest.assertRanInModeAndPassed(mode, text);
      if (!interpreted) {
        String level = switch (mode) {
          case C1_ONLY -> "1";
          case C2_ONLY -> "";
          default -> "4";
        };
        for (String form : new String[] {"sinhForm", "coshForm", "tanhForm"}) {
          assertTrue(HypotTest.compiledAtCheck(text, level, "ProofsTest$L24NanLanes::" + form),
              mode + ", " + bits + " bits: " + form + " was not compiled at its tier when checked");
        }
      }
    }
  }

  // L25: pow's words in long lanes, as Varka emits them (e_pow.c lines 210-307 in 64-bit words).
  private static final long L25_COMMON_LO = 0x00100000_00000000L;
  private static final long L25_COMMON_HI = 0x7ff00000_00000000L;
  private static final long L25_HIGH_WORD = 0xffffffff_00000000L;
  private static final long L25_LOW_WORD = 0x00000000_ffffffffL;
  private static final long L25_HI_SIGNIFICAND = 0x000fffffL;
  private static final long L25_DK_MAGIC_BITS = 0x4338000000000000L; // 0x1.8p52
  private static final long L25_SPLIT_LOW = 0x3988EL;
  private static final long L25_SPLIT_HIGH = 0xBB67AL;
  private static final long L25_OVERFLOW_WORD = 0x40900000L;
  private static final long L25_UNDERFLOW_WORD = 0x4090cc00L;
  private static final long L25_HALF_WORD = 0x3fe00000L;
  private static final long L25_HY_HUGE = 0x41e00000L;

  /** The faults of L25's controls: each a form of the long lanes that is not the proven one. */
  private enum L25Fault {
    NONE,
    /** {@code j = __HI(z)} by a logical shift: the sign-extended word becomes an unsigned one. */
    LOGICAL_J,
    /** Part 1 on {@code |x|}'s bits, as the planted {@code pow.guardAdmitsNegativeX} has it. */
    ABS_X
  }

  /**
   * What L25's scalar transcription of Varka's expansion gives on a lane: the guard as the long
   * lanes compute it ({@code rare} is parts 1 to 5 of L19, {@code late} 6 and 7), the result,
   * and the words L25 (b) bounds. {@code parts} has bit {@code p - 1} set when part {@code p}
   * holds.
   */
  private record L25Out(boolean rare, boolean late, int parts, double result, long ix, long n,
      long thWord, boolean k1, boolean k2, boolean aboveHalf, long kz, long kn, long nExp,
      long jr) {
    boolean guarded() {
      return rare || late;
    }
  }

  private static boolean l25Hi(long bits, long word) {
    return (bits >>> 32) > word;
  }

  /** {@code (double) n} as L7: the add and the subtract of {@code 0x1.8p52}. */
  private static double l25Dk(long n) {
    return Double.longBitsToDouble(n + L25_DK_MAGIC_BITS) - 0x1.8p52;
  }

  private static double l25Low(double v) {
    return Double.longBitsToDouble(Double.doubleToRawLongBits(v) & L25_HIGH_WORD);
  }

  private static double l25From(long bits) {
    return Double.longBitsToDouble(bits);
  }

  /**
   * Varka's expansion of e_pow.c lines 210 to 307 over {@code long} words, operation by
   * operation: Java's {@code long} shifts mask the count to six bits, as the Vector API's do.
   */
  private static L25Out l25LongForm(double x, double y, L25Fault fault) {
    long xb = Double.doubleToRawLongBits(x);
    long yb = Double.doubleToRawLongBits(y);
    long ay = yb & Long.MAX_VALUE;
    long part1 = fault == L25Fault.ABS_X ? xb & Long.MAX_VALUE : xb;
    boolean p1 = !(part1 >= L25_COMMON_LO && part1 < L25_COMMON_HI);
    boolean p2 = xb == Pow.X_ONE_BITS;
    boolean p3 = ay == 0L;
    boolean p4 = l25Hi(ay, L25_HY_HUGE);
    boolean p5 = yb == Pow.Y_ONE_BITS || yb == Pow.Y_MINUS_ONE_BITS || yb == Pow.Y_TWO_BITS
        || yb == Pow.Y_HALF_BITS;
    boolean rare = p1 || p2 || p3 || p4 || p5;
    long ix = xb >>> 32;
    long n = (ix >>> 20) - 0x3ffL;
    long j = ix & L25_HI_SIGNIFICAND;
    long ixn = j | 0x3ff00000L;
    boolean pastLow = j > L25_SPLIT_LOW;
    boolean belowHigh = j < L25_SPLIT_HIGH;
    boolean k1 = pastLow && belowHigh;
    boolean k2 = pastLow && !belowHigh;
    n = k2 ? n + 1 : n;
    ixn = k2 ? ixn - 0x00100000L : ixn;
    double ax = l25From((ixn << 32) | (xb & L25_LOW_WORD));
    double bp = k1 ? PowTest.BP[1] : PowTest.ONE;
    double u = ax - bp;
    double v = PowTest.ONE / (ax + bp);
    double ss = u * v;
    double sH = l25Low(ss);
    long thWord = ((ixn >> 1) | 0x20000000L) + 0x00080000L + (k1 ? 1L << 18 : 0L);
    double tH = l25From(thWord << 32);
    double tL = ax - (tH - bp);
    double sL = v * ((u - sH * tH) - sH * tL);
    double s2 = ss * ss;
    double r = s2 * s2 * (PowTest.L1 + s2 * (PowTest.L2 + s2 * (PowTest.L3 + s2 * (PowTest.L4
        + s2 * (PowTest.L5 + s2 * PowTest.L6)))));
    r = r + sL * (sH + ss);
    double s2h = sH * sH;
    double tH2 = l25Low((3.0 + s2h) + r);
    double tL2 = r - ((tH2 - 3.0) - s2h);
    double u2 = sH * tH2;
    double v2 = sL * tH2 + tL2 * ss;
    double pH = l25Low(u2 + v2);
    double pL = v2 - (pH - u2);
    double zH = PowTest.CP_H * pH;
    double zL = (PowTest.CP_L * pH + pL * PowTest.CP) + (k1 ? PowTest.DP_L[1] : 0.0);
    double t = l25Dk(n);
    double dpH = k1 ? PowTest.DP_H[1] : 0.0;
    double t1 = l25Low(((zH + zL) + dpH) + t);
    double t2 = zL - (((t1 - t) - dpH) - zH);
    double y1 = l25From(yb & L25_HIGH_WORD);
    double pL2 = (y - y1) * t1;
    pL2 = pL2 + y * t2;
    double pH2 = y1 * t1;
    long zb = Double.doubleToRawLongBits(pL2 + pH2);
    long jz = fault == L25Fault.LOGICAL_J ? zb >>> 32 : zb >> 32;
    long iz = jz & 0x7fffffffL;
    boolean p6 = jz >= L25_OVERFLOW_WORD || iz >= L25_UNDERFLOW_WORD;
    long kz = (iz >> 20) - 0x3ffL;
    boolean aboveHalf = iz > L25_HALF_WORD;
    long nz = jz + (0x00100000L >> (kz + 1));
    long kn = ((nz & 0x7fffffffL) >> 20) - 0x3ffL;
    double tz = l25From((nz & ~(L25_HI_SIGNIFICAND >> kn)) << 32);
    long nAbs = ((nz & L25_HI_SIGNIFICAND) | 0x00100000L) >> (20 - kn);
    long nExp = aboveHalf ? (jz < 0 ? -nAbs : nAbs) : 0L;
    pH2 = aboveHalf ? pH2 - tz : pH2;
    double te = l25Low(pL2 + pH2);
    double ue = te * PowTest.LG2_H;
    double ve = (pL2 - (te - pH2)) * PowTest.LG2 + te * PowTest.LG2_L;
    double ze = ue + ve;
    double we = ve - (ze - ue);
    double tt = ze * ze;
    double t1e = ze - tt * (PowTest.P1 + tt * (PowTest.P2 + tt * (PowTest.P3 + tt * (PowTest.P4
        + tt * PowTest.P5))));
    double re = (ze * t1e) / (t1e - 2.0) - (we + ze * we);
    double zr = 1.0 - (re - ze);
    long zrb = Double.doubleToRawLongBits(zr);
    long jr = (zrb >> 32) + (nExp << 20);
    boolean p7 = (jr >> 20) <= 0;
    double result = l25From((jr << 32) | (zrb & L25_LOW_WORD));
    int parts = (p1 ? 1 : 0) | (p2 ? 2 : 0) | (p3 ? 4 : 0) | (p4 ? 8 : 0) | (p5 ? 16 : 0)
        | (p6 ? 32 : 0) | (p7 ? 64 : 0);
    return new L25Out(rare, p6 || p7, parts, result, ix, n, thWord, k1, k2, aboveHalf, kz, kn,
        nExp, jr);
  }

  /** The pairs L25 runs on: the guard's boundaries, the gate's draws and uniform bit draws. */
  private static Inputs.Pairs l25Inputs() {
    Inputs.Pairs sampled = Inputs.cross(Inputs.sampled(25L, 400), Inputs.sampled(26L, 400));
    Inputs.Pairs known = PowTest.guardInputs(25L, 1 << 16);
    double[] x = Inputs.concat(Inputs.concat(known.x(), PowTest.guardBoundaryPairs().x()),
        sampled.x());
    double[] y = Inputs.concat(Inputs.concat(known.y(), PowTest.guardBoundaryPairs().y()),
        sampled.y());
    return new Inputs.Pairs(x, y);
  }

  /**
   * L25 (a), (b) and (c) on scalar Java: the long-lane form agrees with {@code PowTest.guard} on
   * every pair (guarded exactly when some part holds), and on every admitted pair its result is
   * {@code PowTest.commonPath}'s, bit for bit, every word lies where (b) says, and every shift
   * count is in [0, 20], where the int's five-bit mask and the long's six-bit one agree.
   */
  @Test
  void l25LongWordsAreTheCs() {
    Inputs.Pairs p = l25Inputs();
    long admitted = 0;
    for (int i = 0; i < p.x().length; i++) {
      double x = p.x()[i];
      double y = p.y()[i];
      L25Out out = l25LongForm(x, y, L25Fault.NONE);
      boolean cGuarded = !PowTest.guard(x, y).isEmpty();
      assertEquals(cGuarded, out.guarded(), Oracle.hex(x) + " " + Oracle.hex(y));
      if (cGuarded) {
        continue;
      }
      admitted++;
      String at = Oracle.hex(x) + " " + Oracle.hex(y);
      assertEquals(Double.doubleToRawLongBits(PowTest.commonPath(x, y).result()),
          Double.doubleToRawLongBits(out.result()), at);
      // (b): the words, and the shift counts that the two masks must read alike.
      assertTrue(out.ix() >= 0x00100000L && out.ix() <= 0x7fefffffL, at);
      assertTrue(out.n() >= -1022 && out.n() <= 1024, at + " n " + out.n());
      assertTrue(out.thWord() >= 0 && out.thWord() < 0x40100000L, at);
      assertEquals((double) out.n(), l25Dk(out.n()), at); // (c)
      assertTrue(out.jr() >= 0x00100000L && out.jr() <= 0x7fefffffL, at + " jr " + out.jr());
      assertTrue(Math.abs(out.nExp()) <= 1075, at + " nExp " + out.nExp());
      if (out.aboveHalf()) {
        assertTrue(out.kz() >= -1 && out.kz() <= 9, at + " kz " + out.kz());
        assertTrue(out.kn() >= -1 && out.kn() <= 10, at + " kn " + out.kn());
        // The counts k+1, k and 20-k, each in [0, 20] (the new k is at least 0).
        assertTrue(out.kz() + 1 >= 0 && out.kz() + 1 <= 20, at);
        assertTrue(out.kn() >= 0 && out.kn() <= 20, at + " kn " + out.kn());
        assertTrue(20 - out.kn() >= 0 && 20 - out.kn() <= 20, at + " 20-kn " + (20 - out.kn()));
      }
    }
    assertTrue(admitted > 10_000, "admitted " + admitted);
  }

  /**
   * L25's controls: {@code j} by a logical shift, and part 1 on {@code |x|}'s bits, each makes
   * the long form disagree with the C (the guard or the result) on some pair, so a form with
   * either hinge false fails {@link #l25LongWordsAreTheCs}.
   */
  @Test
  void l25FalseHingesAreCaught() {
    Inputs.Pairs p = l25Inputs();
    for (L25Fault fault : new L25Fault[] {L25Fault.LOGICAL_J, L25Fault.ABS_X}) {
      assertRefuted(() -> {
        long guardDiffers = 0;
        long resultDiffers = 0;
        for (int i = 0; i < p.x().length; i++) {
          double x = p.x()[i];
          double y = p.y()[i];
          L25Out out = l25LongForm(x, y, fault);
          boolean cGuarded = !PowTest.guard(x, y).isEmpty();
          if (cGuarded != out.guarded()) {
            guardDiffers++;
          } else if (!cGuarded && Double.doubleToRawLongBits(out.result())
              != Double.doubleToRawLongBits(PowTest.commonPath(x, y).result())) {
            resultDiffers++;
          }
        }
        if (guardDiffers + resultDiffers > 0) {
          // Report as an oracle does: lanes differ.
          throw new AssertionFailedError(fault + ": lanes differ, guard " + guardDiffers
              + ", result " + resultDiffers);
        }
      });
    }
  }

  /**
   * L25's inputs reach what the lemma says they survive: each of the seven guard parts, the
   * three intervals (both {@code k} branches and the {@code n += 1} one), both sides of {@code i
   * > 0x3fe00000} among admitted lanes, and both signs of {@code z} above it.
   */
  @Test
  void l25InputsAreNotVacuous() {
    Inputs.Pairs p = l25Inputs();
    int partsSeen = 0;
    long k1 = 0;
    long k2 = 0;
    long k0 = 0;
    long above = 0;
    long notAbove = 0;
    long negativeAbove = 0;
    for (int i = 0; i < p.x().length; i++) {
      L25Out out = l25LongForm(p.x()[i], p.y()[i], L25Fault.NONE);
      partsSeen |= out.parts();
      if (out.guarded()) {
        continue;
      }
      if (out.k1()) {
        k1++;
      } else if (out.k2()) {
        k2++;
      } else {
        k0++;
      }
      if (out.aboveHalf()) {
        above++;
        if (out.nExp() < 0) {
          negativeAbove++;
        }
      } else {
        notAbove++;
      }
    }
    assertEquals(0x7f, partsSeen, "guard parts reached (bit p-1 is part p)");
    assertTrue(k1 > 100 && k2 > 100 && k0 > 100, "k1 " + k1 + ", k2 " + k2 + ", k0 " + k0);
    assertTrue(above > 100 && notAbove > 100, "above " + above + ", not above " + notAbove);
    assertTrue(negativeAbove > 100, "negative z above half: " + negativeAbove);
  }

  /**
   * L24 (c)'s forms, and the child of {@link #l24NanLanesInEveryJitMode}: args are the unchecked
   * warm-up calls of each form and the width in bits.
   */
  static final class L24NanLanes {
    private L24NanLanes() {}

    /** e_sinh.c line 56: {@code x+x}. */
    static DoubleVector sinhForm(DoubleVector x) {
      return x.add(x);
    }

    /** e_cosh.c line 59: {@code x*x}. */
    static DoubleVector coshForm(DoubleVector x) {
      return x.mul(x);
    }

    /** s_tanh.c lines 62-63: {@code one/x+one} for {@code jx >= 0}, else {@code one/x-one}. */
    static DoubleVector tanhForm(DoubleVector x) {
      var species = x.species();
      DoubleVector one = DoubleVector.broadcast(species, 1.0);
      DoubleVector quotient = one.div(x);
      VectorMask<Double> negative = Lanes.bits(x).compare(VectorOperators.LT, 0L).cast(species);
      return quotient.add(one).blend(quotient.sub(one), negative);
    }

    /** The three forms against {@code StrictMath} by raw bits over {@code xs}. */
    static void check(jdk.incubator.vector.VectorSpecies<Double> species, double[] xs) {
      Oracle.assertUnary("l24 sinh x+x", species, L24NanLanes::sinhForm, StrictMath::sinh, xs);
      Oracle.assertUnary("l24 cosh x*x", species, L24NanLanes::coshForm, StrictMath::cosh, xs);
      Oracle.assertUnary("l24 tanh one/x +- one", species, L24NanLanes::tanhForm,
          StrictMath::tanh, xs);
    }

    public static void main(String[] args) {
      int warmCalls = Integer.parseInt(args[0]);
      var species = jdk.incubator.vector.VectorSpecies.of(double.class,
          jdk.incubator.vector.VectorShape.forBitSize(Integer.parseInt(args[1])));
      System.out.println("jvm: "
          + java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()
          + " | " + System.getProperty("java.vm.info"));
      double[] xs = l24NonFiniteInputs();
      int n = species.length();
      // Calls, not passes: C2 without tiers compiles after 10,000 (CompileThreshold), and a pass
      // is fewer calls the wider the vector.
      int calls = 0;
      while (calls < warmCalls) {
        for (int j = 0; j + n <= xs.length && calls < warmCalls; j += n, calls++) {
          DoubleVector x = DoubleVector.fromArray(species, xs, j);
          sinhForm(x);
          coshForm(x);
          tanhForm(x);
        }
      }
      System.out.println("warm-up: " + calls + " calls of each form, unchecked");
      System.out.println("checking pass");
      boolean failed = false;
      try {
        l24AssertEveryPatternInEveryLane(xs, n);
        check(species, xs);
        System.out.println("pass 1: " + xs.length + " lanes at " + species.vectorBitSize()
            + " bits");
      } catch (AssertionError e) {
        System.out.println("pass 1: " + e.getMessage());
        failed = true;
      }
      System.out.println(failed ? "result: FAILED" : "result: ok");
      System.exit(failed ? 1 : 0);
    }
  }
}
