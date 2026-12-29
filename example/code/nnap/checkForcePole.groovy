package code.nnap

import jse.atom.AtomData
import jsex.nnap.NNAP


/**
 * Check NNAP forces against finite differences of the energy when
 * a neighbor lies exactly on the z axis (dx = dy = 0), where the
 * azimuth angle phi of the spherical harmonics is undefined.
 *
 * Uses an artificial single-element model, so no potential file is needed.
 */

final int NMAX = 3, LMAX = 6, HIDDEN = 5
final int DIM = (NMAX+1)*(LMAX+1)

// artificial model with fixed pseudo-random weights
def rng = new Random(123456789L)
def randoms = {int n, double scale -> (0..<n).collect {scale*rng.nextGaussian()}}
def model = [
    version: 5, units: 'metal',
    models: [[
        symbol: 'W',
        basis: [type: 'spherical_chebyshev', nmax: NMAX, lmax: LMAX, l3max: 0, l4max: 0, rcut: 6.0d, wtype: 'default', post_fuse: false],
        norm_mu_eng: 0.0d, norm_sigma_eng: 1.0d, ref_eng: 0.0d,
        norm_mu: [0.0d]*DIM, norm_sigma: [1.0d]*DIM,
        nn: [
            type: 'feed_forward', input_dim: DIM, hidden_dims: [HIDDEN],
            hidden_weights: [(0..<HIDDEN).collect {randoms(DIM, 0.3d)}],
            hidden_biases: [randoms(HIDDEN, 0.3d)],
            output_weight: randoms(HIDDEN, 1.0d), output_bias: 0.0d
        ]
    ]]
]

// atom 1 and 2 are exactly above and below atom 0, atom 3 and 4 break the symmetry
def positions = [
    [10.0d, 10.0d, 10.0d],
    [10.0d, 10.0d, 12.5d],
    [10.0d, 10.0d,  7.2d],
    [10.9d, 12.1d, 10.6d],
    [ 8.1d, 11.2d,  9.1d]
]
def toData = {List pos ->
    def builder = AtomData.builder()
    pos.each {builder.add(it[0] as double, it[1] as double, it[2] as double, 'W')}
    return builder.setBox(20.0d, 20.0d, 20.0d).build()
}

double maxDiff = 0.0d
def pot = new NNAP(model)
try {
    pot.setData(toData(positions)).calculate()
    def forces = pot.forces().collect {it.copy()} // [fx, fy, fz]
    final double h = 1.0e-4d
    println('atom axis           force   -dE/dx (numeric)      difference')
    for (i in 0..<positions.size()) for (k in 0..<3) {
        def energies = [h, -h].collect {double d ->
            def moved = positions.collect {it.clone()}
            moved[i][k] += d
            pot.setData(toData(moved)).calculate()
            return pot.energy()
        }
        double numeric = -(energies[0]-energies[1]) / (2*h)
        double force = forces[k].get(i)
        double diff = Math.abs(force - numeric)
        maxDiff = Math.max(maxDiff, diff)
        println(String.format(Locale.ROOT, '%4d    %s  %14.8f     %14.8f  %14.2e', i, 'xyz'[k], force, numeric, diff))
    }
} finally {
    pot.close()
}
println(String.format(Locale.ROOT, 'max difference: %.2e eV/A -> %s', maxDiff, maxDiff<1.0e-6d ? 'OK' : 'WRONG FORCES'))
assert maxDiff < 1.0e-6d
