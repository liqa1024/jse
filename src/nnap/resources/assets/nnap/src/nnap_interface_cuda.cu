#include "nnap_main.hpp"

#include <cstdint>

// >>> NNAPGEN REMOVE
#define __NNAPGEN_CUDA_BLOCKSIZE__ 256
#define __NNAPGENS_ctype__ 1
// <<< NNAPGEN REMOVE

namespace JSE_NNAP {

static __global__ void initLammpsTypeKernel(int nlocalghost, int *type, int *aLmpType2NNAPType) {
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocalghost) return;
    type[i] = aLmpType2NNAPType[type[i]];
}
static __global__ void initGpumdTypeKernel(int nlocalghost, int *type) {
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocalghost) return;
    type[i] = type[i] + 1; // GPUMD start from 0
}

static __global__ void initNeighborKernel(int nlocal,
        int *nmerges, int **mergeSorted,
        flt_t **cutsq, int *nlsize, int *nlidx,
        int *rMgNlSize, int *rMgNlIdx,
        double *posx, double *posy, double *posz, int *type) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const double xi = posx[i];
    const double yi = posy[i];
    const double zi = posz[i];
    const int ctype = type[i];
    
    const int jnum = nlsize[i];
    const flt_t *cutsq_ = cutsq[ctype-1];
    const int nmerges_ = nmerges[ctype-1];
    const int *mergeSorted_ = mergeSorted[ctype-1];
    int tNlSize = 0;
    flt_t cutsqL = ZERO;
    for (int kk = 0; kk < nmerges_; ++kk) {
        const int k = mergeSorted_[kk];
        const flt_t cutsqR = cutsq_[k];
        for (int jj = 0; jj < jnum; ++jj) {
            const int j = nlidx[(size_t)jj*nlocal + i];
            // Note that dxyz in jse and lammps are defined oppositely
            const flt_t dx = (flt_t)(posx[j] - xi);
            const flt_t dy = (flt_t)(posy[j] - yi);
            const flt_t dz = (flt_t)(posz[j] - zi);
            const flt_t rsq = dx*dx + dy*dy + dz*dz;
            if (rsq>=cutsqL && rsq<cutsqR) {
                rMgNlIdx[(size_t)tNlSize*nlocal + i] = j;
                ++tNlSize;
            }
        }
        rMgNlSize[(k+1)*nlocal + i] = tNlSize;
        cutsqL = cutsqR;
    }
    // total on k=0
    rMgNlSize[i] = tNlSize;
}

template <int EEITHER, int VTOTAL, int VATOM>
static __global__ void computeLammpsKernel(int nlocal, int nghost,
        int *aMgNlSize, int *aMgNlIdx,
        double *posx, double *posy, double *posz, int *type,
        flt_t *eatom0, flt_t *f, flt_t *vatom0, flt_t *vatom1,
        flt_t *rGradNlDx, flt_t *rGradNlDy, flt_t *rGradNlDz,
        flt_t **aFpHyperParam, flt_t **aFpParam, flt_t **aNormParam, flt_t **aNnParam) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const int nlocalghost = nlocal + nghost;
    const int ctype = type[i];
    const int tNlSize = aMgNlSize[i];
    
    // manual clear required for backward in force
    flt_t eng = ZERO;
    for (int jj = 0; jj < tNlSize; ++jj) {
        rGradNlDx[(size_t)jj*nlocal + i] = ZERO;
        rGradNlDy[(size_t)jj*nlocal + i] = ZERO;
        rGradNlDz[(size_t)jj*nlocal + i] = ZERO;
    }
    
// >>> NNAPGEN SWITCH
    flt_t rFpOrGradFp[__NNAPGENX_FP_SIZE__];
    fpForwardGpu<__NNAPGENS_ctype__>(nlocal, i, ctype,
        aMgNlSize, aMgNlIdx, rFpOrGradFp,
        posx, posy, posz, type,
        aFpHyperParam, aFpParam
    );
    {
        flt_t rNnGradCache[__NNAPGENX_NN_SIZE_HB__];
        normedNnForwardGpu<__NNAPGENS_ctype__>(
            ctype, &eng, rFpOrGradFp,
            aNormParam, aNnParam, rNnGradCache
        );
        // manual clear required for backward in force
        fill<__NNAPGENX_FP_SIZE__>(rFpOrGradFp, ZERO);
        normedNnBackwardGpu<__NNAPGENS_ctype__>(
            ctype, ONE, rFpOrGradFp,
            aNormParam, aNnParam, rNnGradCache
        );
    }
    fpBackwardGpu<__NNAPGENS_ctype__>(nlocal, i, ctype,
        aMgNlSize, aMgNlIdx, rFpOrGradFp,
        posx, posy, posz, type,
        rGradNlDx, rGradNlDy, rGradNlDz,
        aFpHyperParam, aFpParam
    );
// <<< NNAPGEN SWITCH (ctype) [FP NN TYPE]
    
    if (EEITHER) {
        eatom0[i] += eng;
    }
    flt_t f0xi = ZERO, f0yi = ZERO, f0zi = ZERO;
    flt_t v0xxi = ZERO, v0yyi = ZERO, v0zzi = ZERO;
    flt_t v0xyi = ZERO, v0xzi = ZERO, v0yzi = ZERO;
    const double xi = (VTOTAL||VATOM) ? posx[i] : 0.0;
    const double yi = (VTOTAL||VATOM) ? posy[i] : 0.0;
    const double zi = (VTOTAL||VATOM) ? posz[i] : 0.0;
    for (int jj = 0; jj < tNlSize; ++jj) {
        const int j = aMgNlIdx[(size_t)jj*nlocal + i];
        const flt_t fxj = rGradNlDx[(size_t)jj*nlocal + i];
        const flt_t fyj = rGradNlDy[(size_t)jj*nlocal + i];
        const flt_t fzj = rGradNlDz[(size_t)jj*nlocal + i];
        f0xi += fxj; f0yi += fyj; f0zi += fzj;
        atomicAdd(f + (0*nlocalghost + j), -fxj);
        atomicAdd(f + (1*nlocalghost + j), -fyj);
        atomicAdd(f + (2*nlocalghost + j), -fzj);
        if (VTOTAL||VATOM) {
            const flt_t dx = (flt_t)(posx[j] - xi);
            const flt_t dy = (flt_t)(posy[j] - yi);
            const flt_t dz = (flt_t)(posz[j] - zi);
            if (VTOTAL) {
                v0xxi -= dx*fxj; v0yyi -= dy*fyj; v0zzi -= dz*fzj;
                v0xyi -= dx*fyj; v0xzi -= dx*fzj; v0yzi -= dy*fzj;
            }
            if (VATOM) {
                atomicAdd(vatom1 + (0*nlocalghost + j), -dx*fxj);
                atomicAdd(vatom1 + (1*nlocalghost + j), -dy*fyj);
                atomicAdd(vatom1 + (2*nlocalghost + j), -dz*fzj);
                atomicAdd(vatom1 + (3*nlocalghost + j), -dx*fyj);
                atomicAdd(vatom1 + (4*nlocalghost + j), -dx*fzj);
                atomicAdd(vatom1 + (5*nlocalghost + j), -dy*fzj);
                atomicAdd(vatom1 + (6*nlocalghost + j), -dy*fxj);
                atomicAdd(vatom1 + (7*nlocalghost + j), -dz*fxj);
                atomicAdd(vatom1 + (8*nlocalghost + j), -dz*fyj);
            }
        }
    }
    atomicAdd(f + (0*nlocalghost + i), f0xi);
    atomicAdd(f + (1*nlocalghost + i), f0yi);
    atomicAdd(f + (2*nlocalghost + i), f0zi);
    if (VTOTAL) {
        vatom0[0*nlocal + i] += v0xxi;
        vatom0[1*nlocal + i] += v0yyi;
        vatom0[2*nlocal + i] += v0zzi;
        vatom0[3*nlocal + i] += v0xyi;
        vatom0[4*nlocal + i] += v0xzi;
        vatom0[5*nlocal + i] += v0yzi;
    }
}
template <int VTOTAL, int VATOM>
static void computeLammpsKernel_(int aGridSize, int aBlockSize,
        int nlocal, int nghost,
        int *aMgNlSize, int *aMgNlIdx,
        double *posx, double *posy, double *posz, int *type,
        int eflagEither,
        flt_t *eatom0, flt_t *f, flt_t *vatom0, flt_t *vatom1,
        flt_t *rGradNlDx, flt_t *rGradNlDy, flt_t *rGradNlDz,
        flt_t **aFpHyperParam, flt_t **aFpParam, flt_t **aNormParam, flt_t **aNnParam) {
    
    if (eflagEither) {
        computeLammpsKernel<TRUE, VTOTAL, VATOM>
                     <<<aGridSize, aBlockSize>>>(nlocal, nghost,
            aMgNlSize, aMgNlIdx,
            posx, posy, posz, type,
            eatom0, f, vatom0, vatom1,
            rGradNlDx, rGradNlDy, rGradNlDz,
            aFpHyperParam, aFpParam, aNormParam, aNnParam
        );
    } else {
        computeLammpsKernel<FALSE, VTOTAL, VATOM>
                     <<<aGridSize, aBlockSize>>>(nlocal, nghost,
            aMgNlSize, aMgNlIdx,
            posx, posy, posz, type,
            eatom0, f, vatom0, vatom1,
            rGradNlDx, rGradNlDy, rGradNlDz,
            aFpHyperParam, aFpParam, aNormParam, aNnParam
        );
    }
}
static void computeLammpsKernel_(int aGridSize, int aBlockSize,
        int nlocal, int nghost,
        int *aMgNlSize, int *aMgNlIdx,
        double *posx, double *posy, double *posz, int *type,
        int eflagEither, int vflag, int vflagAtom,
        flt_t *eatom0, flt_t *f, flt_t *vatom0, flt_t *vatom1,
        flt_t *rGradNlDx, flt_t *rGradNlDy, flt_t *rGradNlDz,
        flt_t **aFpHyperParam, flt_t **aFpParam, flt_t **aNormParam, flt_t **aNnParam) {
    
    if (vflagAtom) {
        computeLammpsKernel_<TRUE, TRUE>(aGridSize, aBlockSize,
            nlocal, nghost,
            aMgNlSize, aMgNlIdx,
            posx, posy, posz, type,
            eflagEither,
            eatom0, f, vatom0, vatom1,
            rGradNlDx, rGradNlDy, rGradNlDz,
            aFpHyperParam, aFpParam, aNormParam, aNnParam
        );
    } else if (vflag) {
        computeLammpsKernel_<TRUE, FALSE>(aGridSize, aBlockSize,
            nlocal, nghost,
            aMgNlSize, aMgNlIdx,
            posx, posy, posz, type,
            eflagEither,
            eatom0, f, vatom0, vatom1,
            rGradNlDx, rGradNlDy, rGradNlDz,
            aFpHyperParam, aFpParam, aNormParam, aNnParam
        );
    } else {
        computeLammpsKernel_<FALSE, FALSE>(aGridSize, aBlockSize,
            nlocal, nghost,
            aMgNlSize, aMgNlIdx,
            posx, posy, posz, type,
            eflagEither,
            eatom0, f, vatom0, vatom1,
            rGradNlDx, rGradNlDy, rGradNlDz,
            aFpHyperParam, aFpParam, aNormParam, aNnParam
        );
    }
}

static __global__ void computeGpumdKernel(int nlocal,
        int *aMgNlSize, int *aMgNlIdx,
        double *posx, double *posy, double *posz, int *type, int *index,
        double *g_fx, double *g_fy, double *g_fz, double *g_virial, double *g_potential,
        flt_t *rGradNlDx, flt_t *rGradNlDy, flt_t *rGradNlDz,
        flt_t **aFpHyperParam, flt_t **aFpParam, flt_t **aNormParam, flt_t **aNnParam) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const int ctype = type[i];
    const int tNlSize = aMgNlSize[i];
    
    // manual clear required for backward in force
    flt_t eng = ZERO;
    for (int jj = 0; jj < tNlSize; ++jj) {
        rGradNlDx[(size_t)jj*nlocal + i] = ZERO;
        rGradNlDy[(size_t)jj*nlocal + i] = ZERO;
        rGradNlDz[(size_t)jj*nlocal + i] = ZERO;
    }
    
// >>> NNAPGEN SWITCH
    flt_t rFpOrGradFp[__NNAPGENX_FP_SIZE__];
    fpForwardGpu<__NNAPGENS_ctype__>(nlocal, i, ctype,
        aMgNlSize, aMgNlIdx, rFpOrGradFp,
        posx, posy, posz, type,
        aFpHyperParam, aFpParam
    );
    {
        flt_t rNnGradCache[__NNAPGENX_NN_SIZE_HB__];
        normedNnForwardGpu<__NNAPGENS_ctype__>(
            ctype, &eng, rFpOrGradFp,
            aNormParam, aNnParam, rNnGradCache
        );
        // manual clear required for backward in force
        fill<__NNAPGENX_FP_SIZE__>(rFpOrGradFp, ZERO);
        normedNnBackwardGpu<__NNAPGENS_ctype__>(
            ctype, ONE, rFpOrGradFp,
            aNormParam, aNnParam, rNnGradCache
        );
    }
    fpBackwardGpu<__NNAPGENS_ctype__>(nlocal, i, ctype,
        aMgNlSize, aMgNlIdx, rFpOrGradFp,
        posx, posy, posz, type,
        rGradNlDx, rGradNlDy, rGradNlDz,
        aFpHyperParam, aFpParam
    );
// <<< NNAPGEN SWITCH (ctype) [FP NN TYPE]
    
    g_potential[i] += eng;
    
    flt_t f0xi = ZERO, f0yi = ZERO, f0zi = ZERO;
    const double xi = posx[i];
    const double yi = posy[i];
    const double zi = posz[i];
    for (int jj = 0; jj < tNlSize; ++jj) {
        const int j = aMgNlIdx[(size_t)jj*nlocal + i];
        const int ji = index[j];
        const flt_t fxj = rGradNlDx[(size_t)jj*nlocal + i];
        const flt_t fyj = rGradNlDy[(size_t)jj*nlocal + i];
        const flt_t fzj = rGradNlDz[(size_t)jj*nlocal + i];
        f0xi += fxj; f0yi += fyj; f0zi += fzj;
        atomicAdd(g_fx + ji, -fxj);
        atomicAdd(g_fy + ji, -fyj);
        atomicAdd(g_fz + ji, -fzj);
        const flt_t dx = (flt_t)(posx[j] - xi);
        const flt_t dy = (flt_t)(posy[j] - yi);
        const flt_t dz = (flt_t)(posz[j] - zi);
        atomicAdd(g_virial + (0*nlocal + ji), -dx*fxj);
        atomicAdd(g_virial + (1*nlocal + ji), -dy*fyj);
        atomicAdd(g_virial + (2*nlocal + ji), -dz*fzj);
        atomicAdd(g_virial + (3*nlocal + ji), -dx*fyj);
        atomicAdd(g_virial + (4*nlocal + ji), -dx*fzj);
        atomicAdd(g_virial + (5*nlocal + ji), -dy*fzj);
        atomicAdd(g_virial + (6*nlocal + ji), -dy*fxj);
        atomicAdd(g_virial + (7*nlocal + ji), -dz*fxj);
        atomicAdd(g_virial + (8*nlocal + ji), -dz*fyj);
    }
    atomicAdd(g_fx + i, f0xi);
    atomicAdd(g_fy + i, f0yi);
    atomicAdd(g_fz + i, f0zi);
}

}

#define __jsefunc__

extern "C" {

__jsefunc__ int jse_nnap_cuda2lammps(
    int nlocal, int nghost, int eflag, int eflagAtom, int vflag, int vflagAtom, int cvflagAtom,
    double **f, double *engVdwl, double *eatom, double *virial, double **vatom, double **cvatom,
    int *ilist, JSE_NNAP::flt_t *fltBuf, JSE_NNAP::flt_t *cudaF,
    JSE_NNAP::flt_t *cudaEatom0, JSE_NNAP::flt_t *cudaVatom0, JSE_NNAP::flt_t *cudaVatom1) {
    
    const int nlocalghost = nlocal + nghost;
    cudaError_t tErr;
    tErr = cudaMemcpy(fltBuf, cudaF, nlocalghost*3L*sizeof(JSE_NNAP::flt_t), cudaMemcpyDeviceToHost);
    if (tErr!=cudaSuccess) return (int)tErr;
    for (int ii = 0; ii < nlocalghost; ++ii) {
        const int i = ilist[ii];
        f[i][0] += (double)fltBuf[0L*nlocalghost + ii];
        f[i][1] += (double)fltBuf[1L*nlocalghost + ii];
        f[i][2] += (double)fltBuf[2L*nlocalghost + ii];
    }
    
    if (eflag || eflagAtom) {
        tErr = cudaMemcpy(fltBuf, cudaEatom0, nlocal*sizeof(JSE_NNAP::flt_t), cudaMemcpyDeviceToHost);
        if (tErr!=cudaSuccess) return (int)tErr;
        for (int ii = 0; ii < nlocal; ++ii) {
            const double tEng = (double)fltBuf[ii];
            *engVdwl += tEng;
            if (eflagAtom) eatom[ilist[ii]] += tEng;
        }
    }
    if (vflag) {
        tErr = cudaMemcpy(fltBuf, cudaVatom0, nlocal*6L*sizeof(JSE_NNAP::flt_t), cudaMemcpyDeviceToHost);
        if (tErr!=cudaSuccess) return (int)tErr;
        for (int ii = 0; ii < nlocal; ++ii) {
            virial[0] += (double)fltBuf[0L*nlocal + ii];
            virial[1] += (double)fltBuf[1L*nlocal + ii];
            virial[2] += (double)fltBuf[2L*nlocal + ii];
            virial[3] += (double)fltBuf[3L*nlocal + ii];
            virial[4] += (double)fltBuf[4L*nlocal + ii];
            virial[5] += (double)fltBuf[5L*nlocal + ii];
        }
    }
    if (cvflagAtom || vflagAtom) {
        tErr = cudaMemcpy(fltBuf, cudaVatom1, nlocalghost*9L*sizeof(JSE_NNAP::flt_t), cudaMemcpyDeviceToHost);
        if (tErr!=cudaSuccess) return (int)tErr;
        if (cvflagAtom) {
            for (int ii = 0; ii < nlocalghost; ++ii) {
                const int i = ilist[ii];
                cvatom[i][0] += (double)fltBuf[0L*nlocalghost + ii];
                cvatom[i][1] += (double)fltBuf[1L*nlocalghost + ii];
                cvatom[i][2] += (double)fltBuf[2L*nlocalghost + ii];
                cvatom[i][3] += (double)fltBuf[3L*nlocalghost + ii];
                cvatom[i][4] += (double)fltBuf[4L*nlocalghost + ii];
                cvatom[i][5] += (double)fltBuf[5L*nlocalghost + ii];
                cvatom[i][6] += (double)fltBuf[6L*nlocalghost + ii];
                cvatom[i][7] += (double)fltBuf[7L*nlocalghost + ii];
                cvatom[i][8] += (double)fltBuf[8L*nlocalghost + ii];
            }
        }
        if (vflagAtom) {
            for (int ii = 0; ii < nlocalghost; ++ii) {
                const int i = ilist[ii];
                vatom[i][0] += (double)fltBuf[0L*nlocalghost + ii];
                vatom[i][1] += (double)fltBuf[1L*nlocalghost + ii];
                vatom[i][2] += (double)fltBuf[2L*nlocalghost + ii];
                vatom[i][3] += (double)fltBuf[3L*nlocalghost + ii];
                vatom[i][4] += (double)fltBuf[4L*nlocalghost + ii];
                vatom[i][5] += (double)fltBuf[5L*nlocalghost + ii];
            }
        }
    }
    return (int)cudaSuccess;
}


__jsefunc__ int jse_nnap_computeLammpsCuda(
    int nlocal, int nghost, int eflagEither, int vflag, int vflagAtom,
    double *posx, double *posy, double *posz, int *type,
    int *nmerges, int **mergeSorted, JSE_NNAP::flt_t **cutsq, int *nlsize, int *nlidx, int *aLmpType2NNAPType,
    JSE_NNAP::flt_t **aFpHyperParam, JSE_NNAP::flt_t **aFpParam, JSE_NNAP::flt_t **aNnParam, JSE_NNAP::flt_t **aNormParam,
    JSE_NNAP::flt_t *f, JSE_NNAP::flt_t *eatom0, JSE_NNAP::flt_t *vatom0, JSE_NNAP::flt_t *vatom1,
    JSE_NNAP::flt_t *rGradNlDx, JSE_NNAP::flt_t *rGradNlDy, JSE_NNAP::flt_t *rGradNlDz,
    int *rMgNlSize, int *rMgNlIdx) {
    
    const int nlocalghost = nlocal + nghost;
    cudaError_t tErr;
    tErr = cudaMemset(f, 0, nlocalghost*3L*sizeof(JSE_NNAP::flt_t));
    if (tErr!=cudaSuccess) return (int)tErr;
    if (eflagEither) {
        tErr = cudaMemset(eatom0, 0, nlocal*sizeof(JSE_NNAP::flt_t));
        if (tErr!=cudaSuccess) return (int)tErr;
    }
    if (vflag) {
        tErr = cudaMemset(vatom0, 0, nlocal*6L*sizeof(JSE_NNAP::flt_t));
        if (tErr!=cudaSuccess) return (int)tErr;
    }
    if (vflagAtom) {
        tErr = cudaMemset(vatom1, 0, nlocalghost*9L*sizeof(JSE_NNAP::flt_t));
        if (tErr!=cudaSuccess) return (int)tErr;
    }
    
    /// begin compute here
    constexpr int tBlockSize = __NNAPGEN_CUDA_BLOCKSIZE__;
    const int tGridSize = (nlocal + tBlockSize-1) / tBlockSize;
    const int tGridSizeLG = (nlocal+nghost + tBlockSize-1) / tBlockSize;
    
    JSE_NNAP::initLammpsTypeKernel<<<tGridSizeLG, tBlockSize>>>(nlocal+nghost,
        type, aLmpType2NNAPType
    );
    JSE_NNAP::initNeighborKernel<<<tGridSize, tBlockSize>>>(nlocal,
        nmerges, mergeSorted,
        cutsq, nlsize, nlidx,
        rMgNlSize, rMgNlIdx,
        posx, posy, posz, type
    );
    JSE_NNAP::computeLammpsKernel_(tGridSize, tBlockSize,
        nlocal, nghost,
        rMgNlSize, rMgNlIdx,
        posx, posy, posz, type,
        eflagEither, vflag, vflagAtom,
        eatom0, f, vatom0, vatom1,
        rGradNlDx, rGradNlDy, rGradNlDz,
        aFpHyperParam, aFpParam, aNormParam, aNnParam
    );
    
    return (int)cudaDeviceSynchronize();
}

__jsefunc__ int jse_nnap_computeGpumd(
    int nlocal, int nghost,
    double *posx, double *posy, double *posz, int *type, int *index,
    int *nmerges, int **mergeSorted, JSE_NNAP::flt_t **cutsq, int *nlsize, int *nlidx,
    JSE_NNAP::flt_t **aFpHyperParam, JSE_NNAP::flt_t **aFpParam, JSE_NNAP::flt_t **aNnParam, JSE_NNAP::flt_t **aNormParam,
    double *g_fx, double *g_fy, double *g_fz, double *g_virial, double *g_potential,
    JSE_NNAP::flt_t *rGradNlDx, JSE_NNAP::flt_t *rGradNlDy, JSE_NNAP::flt_t *rGradNlDz,
    int *rMgNlSize, int *rMgNlIdx) {
    
    /// begin compute here
    constexpr int tBlockSize = __NNAPGEN_CUDA_BLOCKSIZE__;
    const int tGridSize = (nlocal + tBlockSize-1) / tBlockSize;
    const int tGridSizeLG = (nlocal+nghost + tBlockSize-1) / tBlockSize;
    
    JSE_NNAP::initGpumdTypeKernel<<<tGridSizeLG, tBlockSize>>>(nlocal+nghost,
        type
    );
    JSE_NNAP::initNeighborKernel<<<tGridSize, tBlockSize>>>(nlocal,
        nmerges, mergeSorted,
        cutsq, nlsize, nlidx,
        rMgNlSize, rMgNlIdx,
        posx, posy, posz, type
    );
    JSE_NNAP::computeGpumdKernel<<<tGridSize, tBlockSize>>>(nlocal,
        rMgNlSize, rMgNlIdx,
        posx, posy, posz, type, index,
        g_fx, g_fy, g_fz, g_virial, g_potential,
        rGradNlDx, rGradNlDy, rGradNlDz,
        aFpHyperParam, aFpParam, aNormParam, aNnParam
    );
    
    return (int)cudaDeviceSynchronize();
}

}
