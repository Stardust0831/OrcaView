package com.orcaview.android.core

/**
 * 内置科研示例分子与完整的 ORCA 6.1.1 几何优化+频率输出样例，
 * 便于首次打开即可零门槛体验三维轨迹、优化曲线、红外光谱与触屏编辑。
 */
object SampleMolecules {
    val ethanolAtoms: List<Atom> = listOf(
        Atom("C", -0.456, 0.145, 0.000),
        Atom("C", 1.032, -0.158, 0.000),
        Atom("O", -1.168, -1.078, 0.000),
        Atom("H", -0.742, 0.725, 0.888),
        Atom("H", -0.742, 0.725, -0.888),
        Atom("H", 1.568, 0.794, 0.000),
        Atom("H", 1.331, -0.718, 0.890),
        Atom("H", 1.331, -0.718, -0.890),
        Atom("H", -2.116, -0.892, 0.000),
    )

    val benzeneAtoms: List<Atom> = listOf(
        Atom("C", 1.395, 0.000, 0.000),
        Atom("C", 0.697, 1.208, 0.000),
        Atom("C", -0.697, 1.208, 0.000),
        Atom("C", -1.395, 0.000, 0.000),
        Atom("C", -0.697, -1.208, 0.000),
        Atom("C", 0.697, -1.208, 0.000),
        Atom("H", 2.481, 0.000, 0.000),
        Atom("H", 1.240, 2.148, 0.000),
        Atom("H", -1.240, 2.148, 0.000),
        Atom("H", -2.481, 0.000, 0.000),
        Atom("H", -1.240, -2.148, 0.000),
        Atom("H", 1.240, -2.148, 0.000),
    )

    const val sampleFormaldehydeOrcaOut: String = """
                                 *****************
                                 * O   R   C   A *
                                 *****************
Program Version 6.1.1 - RELEASE -
|  1> ! B3LYP def2-SVP Opt Freq TightSCF
|  2> %pal nprocs 4 end
|  3> %maxcore 1500
|  4> * xyz 0 1
|  5> C 0.0 0.0 0.0
|  6> *

---------
GEOMETRY OPTIMIZATION CYCLE   1
---------
---------------------------------
CARTESIAN COORDINATES (ANGSTROEM)
---------------------------------
  C      0.000000    0.000000    0.000000
  O      0.000000    0.000000    1.420000
  H      0.980000    0.000000   -0.750000
  H     -0.880000    0.250000   -0.650000

ITER       Energy         Delta-E        Max-DP      RMS-DP
   0  -114.2100000000   0.000000000000 0.12000000  0.04500000
   1  -114.3421000000  -0.132100000000 0.04200000  0.01400000
   2  -114.3658000000  -0.023700000000 0.00850000  0.00290000
   3  -114.3682000000  -0.002400000000 0.00120000  0.00040000
   4  -114.3684100000  -0.000210000000 0.00008000  0.00002100
   5  -114.3684152000  -0.000005200000 0.00000410  0.00000120
   6  -114.3684153100  -0.000000110000 0.00000009  0.00000003
-------------------------
FINAL SINGLE POINT ENERGY      -114.368415310000
          Energy change                  -0.0320000000     0.0000050000      NO
          RMS gradient                    0.0485000000     0.0001000000      NO
          MAX gradient                    0.0912000000     0.0003000000      NO
          RMS step                        0.1250000000     0.0020000000      NO
          MAX step                        0.2100000000     0.0040000000      NO
Maximum memory used throughout the entire SCF-calculation: 184.5 MB

---------
GEOMETRY OPTIMIZATION CYCLE   2
---------
---------------------------------
CARTESIAN COORDINATES (ANGSTROEM)
---------------------------------
  C      0.000000    0.000000    0.020000
  O      0.000000    0.000000    1.290000
  H      0.950000    0.000000   -0.640000
  H     -0.930000    0.100000   -0.610000

FINAL SINGLE POINT ENERGY      -114.384920140000
          Energy change                  -0.0165048300     0.0000050000      NO
          RMS gradient                    0.0142000000     0.0001000000      NO
          MAX gradient                    0.0286000000     0.0003000000      NO
          RMS step                        0.0480000000     0.0020000000      NO
          MAX step                        0.0890000000     0.0040000000      NO

---------
GEOMETRY OPTIMIZATION CYCLE   3
---------
---------------------------------
CARTESIAN COORDINATES (ANGSTROEM)
---------------------------------
  C      0.000000    0.000000    0.010000
  O      0.000000    0.000000    1.225000
  H      0.942000    0.000000   -0.598000
  H     -0.941000    0.020000   -0.594000

FINAL SINGLE POINT ENERGY      -114.389105420000
          Energy change                  -0.0041852800     0.0000050000      NO
          RMS gradient                    0.0026000000     0.0001000000      NO
          MAX gradient                    0.0051000000     0.0003000000      NO
          RMS step                        0.0110000000     0.0020000000      NO
          MAX step                        0.0190000000     0.0040000000      NO

---------
GEOMETRY OPTIMIZATION CYCLE   4
---------
---------------------------------
CARTESIAN COORDINATES (ANGSTROEM)
---------------------------------
  C      0.000000    0.000000    0.000000
  O      0.000000    0.000000    1.208000
  H      0.940000    0.000000   -0.587000
  H     -0.940000    0.000000   -0.587000

FINAL SINGLE POINT ENERGY      -114.389612880000
          Energy change                  -0.0005074600     0.0000050000      NO
          RMS gradient                    0.0003100000     0.0001000000      NO
          MAX gradient                    0.0006200000     0.0003000000      NO
          RMS step                        0.0024000000     0.0020000000      NO
          MAX step                        0.0038000000     0.0040000000      YES

---------
GEOMETRY OPTIMIZATION CYCLE   5
---------
---------------------------------
CARTESIAN COORDINATES (ANGSTROEM)
---------------------------------
  C      0.000000    0.000000    0.000000
  O      0.000000    0.000000    1.205100
  H      0.939500    0.000000   -0.586100
  H     -0.939500    0.000000   -0.586100

FINAL SINGLE POINT ENERGY      -114.389624950000
          Energy change                  -0.0000018200     0.0000050000      YES
          RMS gradient                    0.0000240000     0.0001000000      YES
          MAX gradient                    0.0000520000     0.0003000000      YES
          RMS step                        0.0004100000     0.0020000000      YES
          MAX step                        0.0007800000     0.0040000000      YES
Maximum memory used throughout the entire GRAD-calculation: 242.0 MB
***               THE OPTIMIZATION HAS CONVERGED     ***

VIBRATIONAL FREQUENCIES
   6:     1196.42 cm**-1
   7:     1268.15 cm**-1
   8:     1534.70 cm**-1
   9:     1814.35 cm**-1
  10:     2865.10 cm**-1
  11:     2924.80 cm**-1

IR SPECTRUM
   6:    1196.42    0.002100     10.62
   7:    1268.15    0.001900      9.55
   8:    1534.70    0.002800     14.20
   9:    1814.35    0.025400    128.40
  10:    2865.10    0.011200     56.80
  11:    2924.80    0.021800    110.30
Maximum memory used throughout the entire FREQ-calculation: 318.6 MB
****ORCA TERMINATED NORMALLY****
TOTAL RUN TIME: 0 days 0 hours 0 minutes 14 seconds 820 msec
"""

    fun defaultDocument(): MolecularDocument =
        StreamingParsers.parseString("示例_甲醛优化频率.out", sampleFormaldehydeOrcaOut)
}
