/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.vecbricks.vfdlibm;

import java.util.Objects;
import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.VectorMask;

/**
 * fdlibm's double functions over {@link DoubleVector} lanes, each lane bit-identical to the
 * {@link StrictMath} method of the same name, NaN payloads and signed zeros included; the one
 * exception is a lane of a function of two arguments ({@code atan2}, {@code hypot}, {@code
 * pow}) where both arguments are NaN with different bits, which is one of the two arguments' bits
 * with the quiet bit set, and for {@code hypot} the sign cleared too (which one is not
 * specified).
 *
 * <p>Every method works on a vector of any species of 128 bits or more (exp, expm1, log, log10,
 * log1p, sinh, cosh, tanh, asin, atan, acos, atan2, hypot and pow hold fdlibm's {@code int} words
 * in int lanes of half the vector's size). Each comes in two forms: one computes every lane, and a
 * masked form computes only the lanes set in {@code live} and returns every other lane of its
 * argument untouched, raw bits and all. An inactive lane never sends the vector down a slow path.
 *
 * <p>Which species to pass. Every species of 128 bits or more gives the same bits. The files under
 * {@code bench/results/}, in the source repository and not in the jar, read what the body allocates
 * at each, in bytes per op, an op being one pass over 1024 doubles. The arm that {@code exp},
 * {@code expm1}, {@code log}, {@code log10} and {@code log1p} call is the finish arm, the one
 * {@code atan2} calls is the guarded arm, and the one {@code cosh} calls is the slice arm; {@code
 * pow} has one arm, named the finish, and {@code hypot} one, named blended, which computes its rare
 * lanes in the vector since #186. The host files of {@code hypot} and {@code pow} ({@code
 * hypot-epyc7763-2026-11-24.txt}, {@code hypot-xeon8573c-2026-11-24-2.txt}, {@code
 * pow-epyc7763-2026-11-23.txt} and {@code pow-xeon8573c-2026-11-24.txt}) read their vector rows at
 * 256 bits, the preferred species and {@code SPECIES_MAX} at 0.071 bytes per op or less, but {@code
 * pow}'s on mixed data ({@code hypot}'s two time 0.3.0's per-lane finish; {@code
 * hypot-pair-epyc7763-2026-11-25.txt} reads #186's body at 0.021 bytes per op or less); the list
 * below predates them. On its mixed data {@code StrictMath.pow}, which finishes {@code pow}'s rare
 * lanes, allocates on some of them itself, so CI's allocation check reads {@code pow}'s rows
 * against an oracle baseline, which they match within 0.1 bytes per op in both host files, and at
 * the laptop's flags and as an AVX2 host in {@code bench/results/pow-alloc-laptop-2026-11-23.txt}
 * (an allocation reading, no timing).
 *
 * <ul>
 *   <li>Covered by {@code bench/alloc-check.py}, which CI runs and which fails a body that
 *       allocates 1 byte per op or more: on x86, 256 bits and {@code
 *       DoubleVector.SPECIES_PREFERRED}, with the runner's own flags and as an AVX2 host; on
 *       GitHub's Arm runner, whose vectors are 128 bits, the preferred species, where all 24 rows
 *       passed ({@code bench/results/alloc-arm-2026-11-20.txt}, an allocation reading and no
 *       timing).
 *   <li>At 128 bits {@code exp} and {@code log} allocate 0.5 to 0.6 million bytes per op on
 *       x86, the finish arm that {@code VFdlibm} calls: on the EPYC 7763, an AVX2 host, in the
 *       files of 20 November 2026 named below, and on the Xeon Platinum 8573C in {@code
 *       bench/results/exp-xeon8573c-2026-11-21.txt} and {@code log-xeon8573c-2026-11-22.txt}.
 *       {@code log10}, {@code log1p} and {@code expm1} have no 128-bit row.
 *   <li>On the EPYC 7763 at 512 bits, which is the Vector API's Java fallback there, each of the
 *       five functions allocates 0.9 to 1.8 million bytes per op. The files of 20 November 2026
 *       hold this reading and the 128-bit one above ({@code exp-epyc7763-2026-11-20.txt}, and
 *       the same for {@code log}, {@code log10}, {@code log1p} and {@code expm1}, in {@code
 *       bench/results/}). {@code sinh}, {@code cosh}, {@code asin}, {@code atan} and {@code
 *       acos} allocate 1.1 to 1.9 million there ({@code sinh-epyc7763-2026-11-21.txt}, {@code
 *       cosh-epyc7763-2026-11-21.txt} and {@code asin-epyc7763-2026-11-22.txt}, and the same for
 *       {@code atan} and {@code acos}); {@code atan2} has no 512-bit row.
 *   <li>{@code DoubleVector.SPECIES_MAX} is none of the fixed shapes. On mixed data (one input
 *       in 16 replaced by one that takes its own path in the C, as each benchmark class
 *       lists), the finish of {@code exp}, {@code expm1}, {@code log}, {@code log10} and
 *       {@code log1p} used to allocate 30432 to 36992 bytes per op there ({@code
 *       bench/results/max-finish-laptop-2026-11-20.txt}, the Xeon 8573C files of 21 November
 *       2026 for all five functions, the EPYC 7763 files of 20 November for {@code exp} and
 *       {@code log10} and of 21 November for all five, and {@code
 *       exp-onediv-xeon8573c-2026-11-03.txt}, which read the old code). It writes out its first
 *       eight lanes with constant indices now, and every {@code *Max} row of {@code exp}, {@code
 *       expm1}, {@code log}, {@code log10}, {@code log1p}, {@code sinh} and {@code cosh} reads
 *       under 0.1 bytes per op ({@code
 *       bench/results/max-finish-alloc-free-laptop-2026-11-21.txt}, a laptop file and not a
 *       headline, read at 512 bits and as an AVX2 host at 256). Where it was timed, the change
 *       cost time on the fixed shapes: on the EPYC 7763 (one AVX2 host) the pair reads {@code
 *       exp}'s two mixed finish rows 7.4% to 9.3% slower by median and 8.3% to 8.9% slower by
 *       best (under the pair's 10% threshold), and {@code log10}'s 2.6% to 4.0% slower by
 *       median and 3.7% to 4.1% by best, and the {@code *Max} rows on mixed data faster ({@code
 *       bench/results/exp-log10-pair-epyc7763-2026-11-21.txt} and {@code
 *       exp-log10-pair-rerun-epyc7763-2026-11-21.txt}); the cause is not known, and no AVX-512
 *       host and no other port was paired. {@code SPECIES_MAX} at 128 bits, and with more than
 *       eight lanes, was not read. On both hosts the {@code *Max} rows of today's {@code sinh}
 *       and {@code cosh} ({@code bench/results/sinh-xeon8573c-2026-11-24.txt} and {@code
 *       sinh-epyc7763-2026-11-23.txt}, and the same for {@code cosh}), of {@code asin}, {@code
 *       atan} and {@code acos}, whose finishes were written in that shape from the start, and of
 *       {@code atan2}, which finishes no lane per lane ({@code asin-xeon8573c-2026-11-22.txt}
 *       and {@code asin-epyc7763-2026-11-22.txt}, and the same for {@code atan}, {@code acos}
 *       and {@code atan2}), read under 0.05 bytes per op, and so do those of today's {@code
 *       expm1}, {@code log}, {@code log10} and {@code log1p} on the Xeon 8573C ({@code
 *       log-xeon8573c-2026-11-22.txt} and {@code log10-xeon8573c-2026-11-22.txt}, three runs
 *       each, and {@code expm1-xeon8573c-2026-11-24.txt} and {@code
 *       log1p-xeon8573c-2026-11-24.txt}, one run each)
 *       and of {@code expm1} and {@code log1p} on the EPYC 7763 ({@code
 *       expm1-epyc7763-2026-11-23.txt} and {@code log1p-epyc7763-2026-11-23.txt}, a run and a
 *       re-run each).
 *   <li>Not measured: any port's speed at 512 bits against 256 on the EPYC 9V74 draws that have
 *       AVX-512 ({@code HARDWARE.md} has only a datapath reading for them, and lists {@code
 *       MaxVectorSize=64}), the speed on Arm of any port but {@code exp}, {@code hypot} and
 *       {@code tanh} (the {@code *-neoversen2-2026-11-29.txt} and {@code
 *       *-neoversen2-2026-11-30.txt} files), and allocation on an Arm host with vectors wider than
 *       128 bits. The {@code tanh-<host>-2026-11-29.txt} files time the arm that finished its
 *       non-finite lanes per lane; {@code tanh-neoversen2-2026-11-30.txt}, {@code
 *       tanh-epyc9v45-2026-11-30.txt}, {@code tanh-epyc7763-2026-11-30.txt}, {@code
 *       tanh-xeon6973p-2026-11-30.txt} and {@code tanh-xeon8573c-2026-11-30.txt} time the present
 *       arm, and the {@code tanh-pair-*} files compare the two. What {@code tanh} allocates is read
 *       only by CI's allocation check.
 * </ul>
 *
 * <p>Each function is ported from fdlibm 5.3's C source, kept in {@code reference/fdlibm-5.3/};
 * the class that holds a function's port names the file it follows and carries its notice.
 *
 * <p>The system property {@code vfdlibm.fault} plants a known fault in a function, to prove that
 * this project's tests catch it, and it works in the shipped jar too: never set it outside those
 * tests, including through {@code JAVA_TOOL_OPTIONS}. A JVM with a fault planted prints a warning
 * to {@code System.err} once, when the first function that reads its faults is initialised. The
 * property and the fault names are for this project's tests only: they are not part of the public
 * API or of the compatibility promise, and any release, a patch included, may rename or remove
 * them. With the property unset, the results are unchanged, and each lane still equals {@code
 * StrictMath}'s.
 */
public final class VFdlibm {

  private VFdlibm() {}

  /**
   * {@code StrictMath.exp} in every lane. Ported from fdlibm 5.3's {@code e_exp.c}.
   *
   * @param x the arguments
   * @return {@code e} raised to each lane of {@code x}
   */
  public static DoubleVector exp(DoubleVector x) {
    return Exp.exp(x, null);
  }

  /**
   * {@code StrictMath.exp} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return {@code e} raised to each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector exp(DoubleVector x, VectorMask<Double> live) {
    return Exp.exp(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.expm1} in every lane. Ported from fdlibm 5.3's {@code s_expm1.c}.
   *
   * @param x the arguments
   * @return {@code e} raised to each lane of {@code x}, less one
   */
  public static DoubleVector expm1(DoubleVector x) {
    return Expm1.expm1(x, null);
  }

  /**
   * {@code StrictMath.expm1} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return {@code e} raised to each live lane of {@code x}, less one, and {@code x} in the others
   */
  public static DoubleVector expm1(DoubleVector x, VectorMask<Double> live) {
    return Expm1.expm1(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.log} in every lane. Ported from fdlibm 5.3's {@code e_log.c}.
   *
   * @param x the arguments
   * @return the natural logarithm of each lane of {@code x}
   */
  public static DoubleVector log(DoubleVector x) {
    return Log.log(x, null);
  }

  /**
   * {@code StrictMath.log} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the natural logarithm of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector log(DoubleVector x, VectorMask<Double> live) {
    return Log.log(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.log10} in every lane. Ported from fdlibm 5.3's {@code e_log10.c}.
   *
   * @param x the arguments
   * @return the base 10 logarithm of each lane of {@code x}
   */
  public static DoubleVector log10(DoubleVector x) {
    return Log10.log10(x, null);
  }

  /**
   * {@code StrictMath.log10} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the base 10 logarithm of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector log10(DoubleVector x, VectorMask<Double> live) {
    return Log10.log10(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.log1p} in every lane. Ported from fdlibm 5.3's {@code s_log1p.c}.
   *
   * @param x the arguments
   * @return the natural logarithm of {@code 1 + x} in each lane of {@code x}
   */
  public static DoubleVector log1p(DoubleVector x) {
    return Log1p.log1p(x, null);
  }

  /**
   * {@code StrictMath.log1p} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the natural logarithm of {@code 1 + x} in each live lane of {@code x}, and {@code x}
   *     in the others
   */
  public static DoubleVector log1p(DoubleVector x, VectorMask<Double> live) {
    return Log1p.log1p(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.sinh} in every lane. Ported from fdlibm 5.3's {@code e_sinh.c}.
   *
   * @param x the arguments
   * @return the hyperbolic sine of each lane of {@code x}
   */
  public static DoubleVector sinh(DoubleVector x) {
    return Sinh.sinh(x, null);
  }

  /**
   * {@code StrictMath.sinh} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the hyperbolic sine of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector sinh(DoubleVector x, VectorMask<Double> live) {
    return Sinh.sinh(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.cosh} in every lane. Ported from fdlibm 5.3's {@code e_cosh.c}.
   *
   * @param x the arguments
   * @return the hyperbolic cosine of each lane of {@code x}
   */
  public static DoubleVector cosh(DoubleVector x) {
    return Cosh.cosh(x, null);
  }

  /**
   * {@code StrictMath.cosh} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the hyperbolic cosine of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector cosh(DoubleVector x, VectorMask<Double> live) {
    return Cosh.cosh(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.tanh} in every lane. Ported from fdlibm 5.3's {@code s_tanh.c}.
   *
   * <p>This is {@code StrictMath.tanh}, which is fdlibm on every host. {@code Math.tanh} may be a
   * HotSpot stub instead, and is not guaranteed to give these bits.
   *
   * <p>The lanes of an infinity are {@code +1} or {@code -1} by blends, which is exactly what the
   * C's {@code one/x+-one} gives. A NaN lane is its input's bits with the quiet bit set, by integer
   * operations, which is what {@code StrictMath.tanh} returns: a test observes that, and no vector
   * unit's NaN is involved ({@code PROOFS.md}, L24 (c)).
   *
   * @param x the arguments
   * @return the hyperbolic tangent of each lane of {@code x}
   */
  public static DoubleVector tanh(DoubleVector x) {
    return Tanh.tanh(x, null);
  }

  /**
   * {@code StrictMath.tanh} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the hyperbolic tangent of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector tanh(DoubleVector x, VectorMask<Double> live) {
    return Tanh.tanh(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.asin} in every lane. Ported from fdlibm 5.3's {@code e_asin.c}.
   *
   * @param x the arguments
   * @return the arc sine of each lane of {@code x}
   */
  public static DoubleVector asin(DoubleVector x) {
    return Asin.asin(x, null);
  }

  /**
   * {@code StrictMath.asin} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the arc sine of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector asin(DoubleVector x, VectorMask<Double> live) {
    return Asin.asin(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.atan} in every lane. Ported from fdlibm 5.3's {@code s_atan.c}.
   *
   * @param x the arguments
   * @return the arctangent of each lane of {@code x}
   */
  public static DoubleVector atan(DoubleVector x) {
    return Atan.atan(x, null);
  }

  /**
   * {@code StrictMath.atan} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the arctangent of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector atan(DoubleVector x, VectorMask<Double> live) {
    return Atan.atan(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.acos} in every lane. Ported from fdlibm 5.3's {@code e_acos.c}.
   *
   * @param x the arguments
   * @return the arc cosine of each lane of {@code x}
   */
  public static DoubleVector acos(DoubleVector x) {
    return Acos.acos(x, null);
  }

  /**
   * {@code StrictMath.acos} in the lanes set in {@code live}; every other lane is {@code x}'s,
   * untouched.
   *
   * @param x the arguments
   * @param live the lanes to compute, of {@code x}'s species
   * @return the arc cosine of each live lane of {@code x}, and {@code x} in the others
   */
  public static DoubleVector acos(DoubleVector x, VectorMask<Double> live) {
    return Acos.acos(x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.atan2(y, x)} in every lane, except that a lane where both arguments are NaN
   * with different bits is one of the two, with the quiet bit set (which one is not specified,
   * since {@code StrictMath}'s own choice varies); every other lane, a NaN beside a finite value
   * included, has {@code StrictMath}'s bits. Ported from fdlibm 5.3's {@code e_atan2.c}.
   *
   * @param y the first arguments, the ordinates
   * @param x the second arguments, the abscissae, of {@code y}'s species
   * @return the angle of each lane's point {@code (x, y)}
   */
  public static DoubleVector atan2(DoubleVector y, DoubleVector x) {
    return Atan2.atan2(y, x, null);
  }

  /**
   * {@link #atan2(DoubleVector, DoubleVector)} in the lanes set in {@code live}; every other lane
   * is {@code y}'s, untouched.
   *
   * @param y the first arguments, the ordinates
   * @param x the second arguments, of {@code y}'s species
   * @param live the lanes to compute, of the same species
   * @return the angle of each live lane, and {@code y} in the others
   */
  public static DoubleVector atan2(DoubleVector y, DoubleVector x, VectorMask<Double> live) {
    return Atan2.atan2(y, x, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.hypot(x, y)} in every lane, except that a lane where both arguments are NaN
   * with different bits is one of the two with the sign cleared and the quiet bit set (which one
   * is not specified, since {@code StrictMath}'s own choice varies); every other lane, a NaN
   * beside a finite value included, has {@code StrictMath}'s bits. Ported from fdlibm 5.3's
   * {@code e_hypot.c}.
   *
   * @param x the first arguments
   * @param y the second arguments, of {@code x}'s species
   * @return {@code sqrt(x*x + y*y)} of each lane, without undue overflow or underflow
   */
  public static DoubleVector hypot(DoubleVector x, DoubleVector y) {
    return Hypot.hypot(x, y, null);
  }

  /**
   * {@link #hypot(DoubleVector, DoubleVector)} in the lanes set in {@code live}; every other lane
   * is {@code x}'s, untouched.
   *
   * @param x the first arguments
   * @param y the second arguments, of {@code x}'s species
   * @param live the lanes to compute, of the same species
   * @return the hypotenuse of each live lane, and {@code x} in the others
   */
  public static DoubleVector hypot(DoubleVector x, DoubleVector y, VectorMask<Double> live) {
    return Hypot.hypot(x, y, Objects.requireNonNull(live, "live"));
  }

  /**
   * {@code StrictMath.pow(x, y)} in every lane, except that a lane where both arguments are NaN
   * with different bits is one of the two with the quiet bit set (which one is not specified,
   * since {@code StrictMath}'s own choice varies); every other lane, a NaN beside a finite value
   * included, has {@code StrictMath}'s bits. Ported from fdlibm 5.3's {@code e_pow.c}: a lane of
   * a positive, normal {@code x} and a finite {@code y} of moderate size is computed in the
   * vector, and every other lane (a special, negative or subnormal {@code x}, a special {@code y}
   * or one past about {@code 2^31}, overflow, underflow and a subnormal result) is finished per
   * lane by {@code StrictMath.pow}.
   *
   * @param x the bases
   * @param y the exponents, of {@code x}'s species
   * @return {@code x} to the power {@code y} in each lane
   */
  public static DoubleVector pow(DoubleVector x, DoubleVector y) {
    return Pow.pow(x, y, null);
  }

  /**
   * {@link #pow(DoubleVector, DoubleVector)} in the lanes set in {@code live}; every other lane is
   * {@code x}'s, untouched.
   *
   * @param x the bases
   * @param y the exponents, of {@code x}'s species
   * @param live the lanes to compute, of the same species
   * @return the power of each live lane, and {@code x} in the others
   */
  public static DoubleVector pow(DoubleVector x, DoubleVector y, VectorMask<Double> live) {
    return Pow.pow(x, y, Objects.requireNonNull(live, "live"));
  }
}
