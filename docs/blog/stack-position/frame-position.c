/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

/*
 * Does a kernel's speed depend on where its stack frame sits, with no JVM involved? The kernel
 * stores 256-bit vectors into a 768-byte array in its own frame and reloads them, each reload
 * feeding the next store through memory. The driver shifts the frame down with
 * alloca(pos * 16 + 16), and the array's page offset moves 32 bytes every second position (alloca
 * rounds, and the kernel's frame is aligned): 512 positions cover 128 distinct page offsets, each
 * four times, over 16 KiB of stack. It times the kernel at each position: all positions in turn,
 * seven passes,
 * the minimum of each (so that a burst of noise on the machine would have to hit the same position
 * in every pass to show). Own code, no third-party source.
 *
 *   gcc -O2 -mavx2 -DMODE=1 -DOFF=8 -o frame-position-off8 frame-position.c   # slots 8 bytes off
 *   gcc -O2 -mavx2 -DMODE=1 -DOFF=0 -o frame-position-off0 frame-position.c   # slots 16-aligned
 *   taskset -c 0 ./frame-position-off8                  # the sweep: one line per position
 *   taskset -c 0 ./frame-position-off8 --want 3856 3870 # one position, by its page offset
 *
 * MODE=0 is a throughput kernel (all stores, then all loads), which showed no effect.
 */
#define _GNU_SOURCE
#include <immintrin.h>
#include <alloca.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <stdint.h>

#ifndef OFF
#define OFF 8
#endif
#ifndef MODE
#define MODE 1
#endif
#define SLOTS 24

static int iters = 100;

__attribute__((noinline)) static double kernel(const double *in, int n, uintptr_t *where) {
  unsigned char raw[SLOTS * 32 + 32] __attribute__((aligned(16)));
  *where = (uintptr_t) raw;
  __m256d acc = _mm256_setzero_pd();
  __m256d v = _mm256_loadu_pd(in);
  for (int it = 0; it < n; it++) {
    for (int j = 0; j < SLOTS; j++) {
      v = _mm256_add_pd(v, _mm256_set1_pd(1.0 + j));
      _mm256_storeu_pd((double *) (raw + OFF + j * 32), v);
    }
    __asm__ volatile("" : : "r"(raw) : "memory");
    for (int j = SLOTS - 1; j >= 0; j--) {
      acc = _mm256_add_pd(acc, _mm256_loadu_pd((const double *) (raw + OFF + j * 32)));
    }
#if MODE == 1
    /* a chain through memory: each reload feeds the next store, so the latency of a store that
       forwards to a load is on the critical path */
    for (int j = 0; j < SLOTS * 4; j++) {
      int a = (j * 7) % SLOTS, b = (j * 7 + 7) % SLOTS;
      __m256d t = _mm256_loadu_pd((const double *) (raw + OFF + a * 32));
      t = _mm256_add_pd(t, _mm256_set1_pd(1e-12));
      _mm256_storeu_pd((double *) (raw + OFF + b * 32), t);
      __asm__ volatile("" : : "r"(raw) : "memory");
    }
    acc = _mm256_add_pd(acc, _mm256_loadu_pd((const double *) (raw + OFF)));
#endif
    v = _mm256_mul_pd(acc, _mm256_set1_pd(1e-9));
  }
  double out[4];
  _mm256_storeu_pd(out, acc);
  return out[0] + out[1] + out[2] + out[3];
}

__attribute__((noinline)) static double at(int pos, const double *in, int n, uintptr_t *where) {
  volatile char *pad = alloca(pos * 16 + 16);
  pad[0] = 1;
  return kernel(in, n, where);
}

static double now(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1e9 + t.tv_nsec;
}

int main(int argc, char **argv) {
  int positions = 512, passes = 7, single = -1, reps = 30000;
  double in[4] = {1, 2, 3, 4}, sink = 0;
  uintptr_t w = 0;
  int want_lo = -1, want_hi = -1;
  for (int i = 1; i < argc; i++) {
    if (!strcmp(argv[i], "--positions")) positions = atoi(argv[++i]);
    else if (!strcmp(argv[i], "--passes")) passes = atoi(argv[++i]);
    else if (!strcmp(argv[i], "--reps")) reps = atoi(argv[++i]);
    else if (!strcmp(argv[i], "--iters")) iters = atoi(argv[++i]);
    else if (!strcmp(argv[i], "--want") && i + 2 < argc) {
      /* the first position whose array starts at a page offset in [lo, hi] */
      want_lo = atoi(argv[i + 1]);
      want_hi = atoi(argv[i + 2]);
      i += 2;
    }
  }
  if (positions < 1 || positions > 4096) {
    fprintf(stderr, "--positions must be from 1 to 4096\n");
    return 1;
  }
  if (want_lo >= 0) {
    for (int p = 0; p < positions; p++) {
      at(p, in, 1, &w);
      if ((int) (w & 0xfff) >= want_lo && (int) (w & 0xfff) <= want_hi) { single = p; break; }
    }
    if (single < 0) { fprintf(stderr, "no position in range\n"); return 1; }
  }
  if (single >= 0) {
    for (int r = 0; r < reps; r++) sink += at(single, in, iters, &w);
    printf("position %d, the array starts at page offset 0x%03lx (sink %g)\n", single,
           (unsigned long) (w & 0xfff), sink);
    return 0;
  }
  static double best[4096];
  static uintptr_t off[4096];
  for (int p = 0; p < positions; p++) best[p] = 1e30;
  for (int pass = 0; pass < passes; pass++)
    for (int p = 0; p < positions; p++) {
      for (int k = 0; k < 3; k++) sink += at(p, in, iters, &w);
      double t0 = now();
      for (int k = 0; k < 20; k++) sink += at(p, in, iters, &w);
      double t = (now() - t0) / (20.0 * iters);
      if (t < best[p]) best[p] = t;
      off[p] = w & 0xfff;
    }
  double lo = 1e30;
  for (int p = 0; p < positions; p++) if (best[p] < lo) lo = best[p];
  /* The stack base is randomized (ASLR) from one launch to the next, so the array's address modulo
     32 is 0 or 16 in a launch: with 32-byte slots on 32-byte boundaries (the 16-aligned variant
     at 0) no slot crosses a page. The sweep says which launch it was. */
  unsigned mask = 0;
  for (int p = 0; p < positions; p++) mask |= 1u << (off[p] % 32 / 16);
  printf("# array address modulo 32 in this launch: %s\n",
         mask == 1 ? "0" : mask == 2 ? "16" : "mixed");
  printf("# position, page offset of the array, ns per iteration (minimum of %d passes), ratio to"
         " the fastest\n", passes);
  for (int p = 0; p < positions; p++)
    printf("%d %lu %.2f %.4f\n", p, (unsigned long) off[p], best[p], best[p] / lo);
  fprintf(stderr, "sink %g\n", sink);
  return 0;
}
