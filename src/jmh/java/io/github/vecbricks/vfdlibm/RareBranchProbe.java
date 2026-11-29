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
 * DIAGNOSTIC, never to merge (branch diag-tanh-avx2). Whether any port's default arm is slower on
 * an AVX2 host when its rare branch has never been taken: each port's {@code VFdlibm} arm at 256
 * bits over its benchmark's common data ({@code common}), and over the same data with one NaN in
 * 1024 inputs ({@code oneRare}), so that the rare branch has been taken once. A port whose {@code
 * oneRare} row is clearly faster than its {@code common} row has the problem of tanh's finish.
 * tanh is the positive control on this branch (its per-lane finish), hypot the negative (blends).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"--add-modules", "jdk.incubator.vector"})
public class RareBranchProbe {

  private static final int N = 1024;
  private static final VectorSpecies<Double> S = DoubleVector.SPECIES_256;

  @Param({"common", "oneRare"})
  public String kind;

  private double[] out = new double[N];
  private double[] expX;
  private double[] expm1X;
  private double[] logX;
  private double[] log10X;
  private double[] log1pX;
  private double[] sinhX;
  private double[] coshX;
  private double[] asinX;
  private double[] acosX;
  private double[] atanX;
  private double[] tanhX;
  private double[] powX;
  private double[] powY;
  private double[] atan2X;
  private double[] atan2Y;
  private double[] hypotX;
  private double[] hypotY;

  @Setup
  public void setUp() {
    if (!kind.equals("common") && !kind.equals("oneRare")) {
      throw new IllegalArgumentException(kind);
    }
    SplittableRandom r = new SplittableRandom(1L);
    expX = new double[N];
    for (int i = 0; i < N; i++) {
      expX[i] = r.nextDouble(-20.0, 20.0);
    }
    rare(expX);
    expm1X = new double[N];
    for (int i = 0; i < N; i++) {
      expm1X[i] = r.nextDouble(-30.0, 30.0);
    }
    rare(expm1X);
    logX = new double[N];
    for (int i = 0; i < N; i++) {
      logX[i] = r.nextDouble(0.001, 1000000.0);
    }
    rare(logX);
    log10X = new double[N];
    for (int i = 0; i < N; i++) {
      log10X[i] = r.nextDouble(0.001, 1000000.0);
    }
    rare(log10X);
    log1pX = new double[N];
    for (int i = 0; i < N; i++) {
      log1pX[i] = r.nextDouble(-0.9, 20.0);
    }
    rare(log1pX);
    sinhX = new double[N];
    for (int i = 0; i < N; i++) {
      sinhX[i] = r.nextDouble(-21.5, 21.5);
    }
    rare(sinhX);
    coshX = new double[N];
    for (int i = 0; i < N; i++) {
      coshX[i] = r.nextDouble(-60.0, 60.0);
    }
    rare(coshX);
    asinX = new double[N];
    for (int i = 0; i < N; i++) {
      asinX[i] = r.nextDouble(-0.99, 0.99);
    }
    rare(asinX);
    acosX = new double[N];
    for (int i = 0; i < N; i++) {
      acosX[i] = r.nextDouble(-0.99, 0.99);
    }
    rare(acosX);
    atanX = new double[N];
    for (int i = 0; i < N; i++) {
      atanX[i] = r.nextDouble(-4.0, 4.0);
    }
    rare(atanX);
    tanhX = new double[N];
    for (int i = 0; i < N; i++) {
      tanhX[i] = r.nextDouble(-25.0, 25.0);
    }
    rare(tanhX);
    powX = new double[N];
    powY = new double[N];
    for (int i = 0; i < N; i++) {
      powX[i] = r.nextDouble(1e-06, 1000000.0);
      powY[i] = r.nextDouble(-10.0, 10.0);
    }
    rare(powX);
    atan2X = new double[N];
    atan2Y = new double[N];
    for (int i = 0; i < N; i++) {
      atan2X[i] = r.nextDouble(-4.0, 4.0);
      atan2Y[i] = r.nextDouble(-4.0, 4.0);
    }
    rare(atan2X);
    hypotX = new double[N];
    hypotY = new double[N];
    for (int i = 0; i < N; i++) {
      hypotX[i] = r.nextDouble(-10.0, 10.0);
      hypotY[i] = r.nextDouble(-10.0, 10.0);
    }
    rare(hypotX);
  }

  /** The one rare lane of the oneRare kind: a NaN at index 777. */
  private void rare(double[] xs) {
    if (kind.equals("oneRare")) {
      xs[777] = Double.NaN;
    }
  }

  @Benchmark
  public double[] exp256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.exp(DoubleVector.fromArray(S, expX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] expm1256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.expm1(DoubleVector.fromArray(S, expm1X, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] log256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.log(DoubleVector.fromArray(S, logX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] log10256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.log10(DoubleVector.fromArray(S, log10X, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] log1p256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.log1p(DoubleVector.fromArray(S, log1pX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] sinh256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.sinh(DoubleVector.fromArray(S, sinhX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] cosh256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.cosh(DoubleVector.fromArray(S, coshX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] asin256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.asin(DoubleVector.fromArray(S, asinX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] acos256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.acos(DoubleVector.fromArray(S, acosX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] atan256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.atan(DoubleVector.fromArray(S, atanX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] tanh256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.tanh(DoubleVector.fromArray(S, tanhX, i)).intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] pow256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.pow(DoubleVector.fromArray(S, powX, i), DoubleVector.fromArray(S, powY, i))
          .intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] atan2256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.atan2(DoubleVector.fromArray(S, atan2X, i), DoubleVector.fromArray(S, atan2Y, i))
          .intoArray(out, i);
    }
    return out;
  }

  @Benchmark
  public double[] hypot256() {
    for (int i = 0; i < N; i += S.length()) {
      VFdlibm.hypot(DoubleVector.fromArray(S, hypotX, i), DoubleVector.fromArray(S, hypotY, i))
          .intoArray(out, i);
    }
    return out;
  }
  /** The benchmark's own call: the guarded arm directly, as Atan2Benchmark.guarded256 does. */
  @Benchmark
  public double[] atan2Guarded256() {
    for (int i = 0; i < N; i += S.length()) {
      Atan2.atan2Guarded(DoubleVector.fromArray(S, atan2X, i), DoubleVector.fromArray(S, atan2Y, i),
          null).intoArray(out, i);
    }
    return out;
  }

  /** The all-blend arm, which has no rare branch: the control of the pair above. */
  @Benchmark
  public double[] atan2Blended256() {
    for (int i = 0; i < N; i += S.length()) {
      Atan2.atan2Blended(DoubleVector.fromArray(S, atan2X, i), DoubleVector.fromArray(S, atan2Y, i),
          null).intoArray(out, i);
    }
    return out;
  }
  /** The package entry VFdlibm.atan2 forwards to, with no VFdlibm layer. */
  @Benchmark
  public double[] atan2Entry256() {
    for (int i = 0; i < N; i += S.length()) {
      Atan2.atan2(DoubleVector.fromArray(S, atan2X, i), DoubleVector.fromArray(S, atan2Y, i),
          null).intoArray(out, i);
    }
    return out;
  }
}
