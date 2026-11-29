/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.vecbricks.vfdlibm;

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * DIAGNOSTIC, never to merge (branch diag-tanh-avx2). Where tanh's vector arm spends its time on
 * an AVX2 host, where it reads 0.95x of the scalar loop on common data and is faster on mixed data
 * than on common: the same 1024 inputs of one kind through the scalar loop, through
 * {@code Expm1.expm1Core} alone on tanh's argument, through the core and the division, through
 * the whole branch-free body, and through {@code Tanh.tanh} with its per-lane finish, at 256
 * bits. Kinds: {@code common} (-25, 25), {@code below22} (-22, 22), {@code small} (-1, 1) the
 * first form, {@code mid} 1 to 22 in magnitude the second form, {@code saturated} 22 to 25 in
 * magnitude, {@code mixed} common with one input in 16 an infinity or a NaN.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"--add-modules", "jdk.incubator.vector"})
public class TanhKindsBench {

  private static final int N = 1024;
  private static final VectorSpecies<Double> S = DoubleVector.SPECIES_256;
  private static final double TWO = 2.0;

  @Param({"common", "oneinf", "mixed"})
  public String kind;

  private double[] in;
  private double[] arg;
  private double[] out;

  @Setup
  public void setUp() {
    SplittableRandom r = new SplittableRandom(1L);
    in = new double[N];
    arg = new double[N];
    out = new double[N];
    double[] rare = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
        Double.longBitsToDouble(0x7ff0_0000_0000_0001L)};
    for (int i = 0; i < N; i++) {
      double sign = r.nextBoolean() ? 1.0 : -1.0;
      switch (kind) {
        case "common" -> in[i] = r.nextDouble(-25.0, 25.0);
        case "oneinf" -> {
          in[i] = r.nextDouble(-25.0, 25.0);
          if (i == 777) {
            in[i] = Double.POSITIVE_INFINITY;
          }
        }
        case "below22" -> in[i] = r.nextDouble(-22.0, 22.0);
        case "small" -> in[i] = r.nextDouble(-1.0, 1.0);
        case "mid" -> in[i] = sign * r.nextDouble(1.0, 22.0);
        case "saturated" -> in[i] = sign * r.nextDouble(22.0, 25.0);
        case "mixed" -> {
          in[i] = r.nextDouble(-25.0, 25.0);
          if (r.nextInt(16) == 0) {
            in[i] = rare[r.nextInt(rare.length)];
          }
        }
        default -> throw new IllegalArgumentException(kind);
      }
      double a = Math.abs(in[i]);
      arg[i] = a >= 1.0 ? TWO * a : -TWO * a; // the argument tanh gives expm1 (NaN stays NaN)
    }
  }

  @Benchmark
  public double[] scalarTanh() {
    for (int i = 0; i < N; i++) {
      out[i] = StrictMath.tanh(in[i]);
    }
    return out;
  }

  /** StrictMath.expm1 of the argument tanh gives it, the scalar baseline of the core. */
  @Benchmark
  public double[] scalarExpm1() {
    for (int i = 0; i < N; i++) {
      out[i] = StrictMath.expm1(arg[i]);
    }
    return out;
  }

  /** Only the core, on the argument tanh builds from x (the abs, the two products, the blend). */
  @Benchmark
  public double[] core256() {
    for (int i = 0; i < N; i += S.length()) {
      DoubleVector x = DoubleVector.fromArray(S, in, i);
      VectorSpecies<Integer> is = Lanes.intSpecies(S);
      IntVector ix = Lanes.hiInt(x, is).and(0x7fffffff);
      VectorMask<Double> ge1 = ix.compare(VectorOperators.GE, 0x3ff00000).cast(S);
      DoubleVector ax = x.lanewise(VectorOperators.ABS);
      Expm1.expm1Core(ax.mul(-TWO).blend(ax.mul(TWO), ge1)).intoArray(out, i);
    }
    return out;
  }

  /** The core and the one division with its two blends (lines 72 and 75), no saturation, no sign. */
  @Benchmark
  public double[] coreDiv256() {
    for (int i = 0; i < N; i += S.length()) {
      DoubleVector x = DoubleVector.fromArray(S, in, i);
      VectorSpecies<Integer> is = Lanes.intSpecies(S);
      IntVector ix = Lanes.hiInt(x, is).and(0x7fffffff);
      VectorMask<Double> ge1 = ix.compare(VectorOperators.GE, 0x3ff00000).cast(S);
      DoubleVector ax = x.lanewise(VectorOperators.ABS);
      DoubleVector t = Expm1.expm1Core(ax.mul(-TWO).blend(ax.mul(TWO), ge1));
      DoubleVector q = t.neg().blend(TWO, ge1).div(t.add(TWO));
      q.blend(DoubleVector.broadcast(S, 1.0).sub(q), ge1).intoArray(out, i);
    }
    return out;
  }

  /** Tanh.tanh's whole branch-free part (everything but the per-lane finish). */
  @Benchmark
  public double[] body256() {
    for (int i = 0; i < N; i += S.length()) {
      DoubleVector x = DoubleVector.fromArray(S, in, i);
      VectorSpecies<Integer> is = Lanes.intSpecies(S);
      IntVector jx = Lanes.hiInt(x, is);
      IntVector ix = jx.and(0x7fffffff);
      VectorMask<Double> ge1 = ix.compare(VectorOperators.GE, 0x3ff00000).cast(S);
      DoubleVector ax = x.lanewise(VectorOperators.ABS);
      DoubleVector t = Expm1.expm1Core(ax.mul(-TWO).blend(ax.mul(TWO), ge1));
      VectorMask<Double> common = ix.compare(VectorOperators.LT, 0x40360000).cast(S);
      VectorMask<Double> tiny = ix.compare(VectorOperators.LT, 0x3c800000).cast(S);
      VectorMask<Double> negative = jx.compare(VectorOperators.LT, 0).cast(S);
      DoubleVector q = t.neg().blend(TWO, ge1).div(t.add(TWO));
      DoubleVector z = q.blend(DoubleVector.broadcast(S, 1.0).sub(q), ge1);
      z = z.blend(Tanh.SATURATED, common.not());
      DoubleVector result = z.blend(z.neg(), negative);
      result = result.blend(x.mul(DoubleVector.broadcast(S, 1.0).add(x)), tiny);
      result.intoArray(out, i);
    }
    return out;
  }

  /** The branch-free part of Tanh.tanh, as one method; the arms below add a branch to it. */
  private static DoubleVector body(DoubleVector x, IntVector jx, IntVector ix) {
    VectorMask<Double> ge1 = ix.compare(VectorOperators.GE, 0x3ff00000).cast(S);
    DoubleVector ax = x.lanewise(VectorOperators.ABS);
    DoubleVector t = Expm1.expm1Core(ax.mul(-TWO).blend(ax.mul(TWO), ge1));
    VectorMask<Double> common = ix.compare(VectorOperators.LT, 0x40360000).cast(S);
    VectorMask<Double> tiny = ix.compare(VectorOperators.LT, 0x3c800000).cast(S);
    VectorMask<Double> negative = jx.compare(VectorOperators.LT, 0).cast(S);
    DoubleVector q = t.neg().blend(TWO, ge1).div(t.add(TWO));
    DoubleVector z = q.blend(DoubleVector.broadcast(S, 1.0).sub(q), ge1);
    z = z.blend(Tanh.SATURATED, common.not());
    DoubleVector result = z.blend(z.neg(), negative);
    return result.blend(x.mul(DoubleVector.broadcast(S, 1.0).add(x)), tiny);
  }

  /** The body and the rare test, with a branch that holds no call and no lane operation. */
  @Benchmark
  public double[] branchOnly256() {
    for (int i = 0; i < N; i += S.length()) {
      DoubleVector x = DoubleVector.fromArray(S, in, i);
      IntVector jx = Lanes.hiInt(x, Lanes.intSpecies(S));
      IntVector ix = jx.and(0x7fffffff);
      DoubleVector result = body(x, jx, ix);
      VectorMask<Double> rare = ix.compare(VectorOperators.GE, 0x7ff00000).cast(S);
      if (rare.anyTrue()) {
        result = result.blend(DoubleVector.broadcast(S, Double.NaN), rare);
      }
      result.intoArray(out, i);
    }
    return out;
  }

  /** The body and the rare test, with only Tanh's while loop in the branch (no unrolled lanes). */
  @Benchmark
  public double[] loopOnly256() {
    for (int i = 0; i < N; i += S.length()) {
      DoubleVector x = DoubleVector.fromArray(S, in, i);
      IntVector jx = Lanes.hiInt(x, Lanes.intSpecies(S));
      IntVector ix = jx.and(0x7fffffff);
      DoubleVector result = body(x, jx, ix);
      VectorMask<Double> rare = ix.compare(VectorOperators.GE, 0x7ff00000).cast(S);
      if (rare.anyTrue()) {
        long rareLanes = rare.toLong();
        while (rareLanes != 0) {
          int lane = Long.numberOfTrailingZeros(rareLanes);
          rareLanes &= rareLanes - 1;
          result = result.withLane(lane, StrictMath.tanh(x.lane(lane)));
        }
      }
      result.intoArray(out, i);
    }
    return out;
  }

  /** The body with the non-finite lanes computed in the vector, one/x+one or one/x-one: no call. */
  static DoubleVector blendRare(DoubleVector x) {
    IntVector jx = Lanes.hiInt(x, Lanes.intSpecies(S));
    IntVector ix = jx.and(0x7fffffff);
    DoubleVector result = body(x, jx, ix);
    VectorMask<Double> rare = ix.compare(VectorOperators.GE, 0x7ff00000).cast(S);
    VectorMask<Double> negative = jx.compare(VectorOperators.LT, 0).cast(S);
    DoubleVector one = DoubleVector.broadcast(S, 1.0);
    DoubleVector inv = one.div(x);
    DoubleVector r = inv.add(one).blend(inv.sub(one), negative);
    return result.blend(r, rare);
  }

  @Benchmark
  public double[] blendRare256() {
    for (int i = 0; i < N; i += S.length()) {
      blendRare(DoubleVector.fromArray(S, in, i)).intoArray(out, i);
    }
    return out;
  }

  /** Bits of blendRare against StrictMath.tanh on the non-finite inputs, every lane position. */
  public static void main(String[] args) {
    long[] bits = {0x7ff0000000000000L, 0xfff0000000000000L, 0x7ff8000000000000L,
        0xfff8000000000000L, 0x7ff0000000000001L, 0xfff0000000000001L, 0x7ff4000000000000L,
        0x7fffffffffffffffL, 0xffffffffffffffffL, 0x7ff8000000000001L, 0x7ff123456789abcdL};
    int bad = 0, n = 0;
    for (long b : bits) {
      for (int pos = 0; pos < S.length(); pos++) {
        double[] a = {0.5, -3.0, 25.0, 1e-300};
        a[pos] = Double.longBitsToDouble(b);
        double[] o = new double[4];
        blendRare(DoubleVector.fromArray(S, a, 0)).intoArray(o, 0);
        for (int k = 0; k < 4; k++) {
          long want = Double.doubleToRawLongBits(StrictMath.tanh(a[k]));
          long got = Double.doubleToRawLongBits(o[k]);
          n++;
          if (want != got) {
            bad++;
            if (bad < 8) {
              System.out.printf("DIFF in %016x lane %d: want %016x got %016x%n",
                  Double.doubleToRawLongBits(a[k]), k, want, got);
            }
          }
        }
      }
    }
    System.out.println("checked " + n + " lanes, " + bad + " differ");
  }

  /** Tanh.tanh itself, the arm the benchmark rows time. */
  @Benchmark
  public double[] full256() {
    for (int i = 0; i < N; i += S.length()) {
      Tanh.tanh(DoubleVector.fromArray(S, in, i), null).intoArray(out, i);
    }
    return out;
  }
}
