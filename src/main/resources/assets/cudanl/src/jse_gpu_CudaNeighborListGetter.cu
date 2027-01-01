#include "jse_gpu_CudaNeighborListGetter.h"

#include <cstdint>

namespace JSE_CUDANL {

static constexpr float JSE_FLT_EPSILON = 1.0e-5f;

static __device__ inline int floor2int(const float val) {
    return __float2int_rd(val);
}
static __device__ inline int ceil2int(const float val) {
    return __float2int_ru(val);
}

static __device__ inline float mixed(
    const float ax, const float ay, const float az,
    const float bx, const float by, const float bz,
    const float cx, const float cy, const float cz) {
    
    return (ay*bz - by*az)*cx + (az*bx - bz*ax)*cy + (ax*by - bx*ay)*cz;
}

static __device__ inline void toDirect(
    float &x, float &y, float &z,
    const float ax, const float ay, const float az,
    const float bx, const float by, const float bz,
    const float cx, const float cy, const float cz) {
    
    const float vol = mixed(ax, ay, az, bx, by, bz, cx, cy, cz);
    float x0 = x, y0 = y, z0 = z;
    float x1 = mixed(bx, by, bz, cx, cy, cz, x0, y0, z0) / vol;
    float y1 = mixed(cx, cy, cz, ax, ay, az, x0, y0, z0) / vol;
    float z1 = mixed(ax, ay, az, bx, by, bz, x0, y0, z0) / vol;
    
    x0 = rint(x1); y0 = rint(y1); z0 = rint(z1);
    x = (abs(x1-x0) < JSE_FLT_EPSILON) ? x0 : x1;
    y = (abs(y1-y0) < JSE_FLT_EPSILON) ? y0 : y1;
    z = (abs(z1-z0) < JSE_FLT_EPSILON) ? z0 : z1;
}

static __device__ __host__ inline int cellIndex(
    const int sliceX, const int sliceY, const int sliceZ,
    const int ci, const int cj, const int ck) {
    return (ci+1) + (sliceX+2)*(cj+1) + (sliceX+2)*(sliceY+2)*(ck+1);
}
static __device__ __host__ inline int cellGhost(
    const int sliceX, const int sliceY, const int sliceZ,
    const int ci, const int cj, const int ck) {
    return (ci<0 || ci>=sliceX || cj<0 || cj>=sliceY || ck<0 || ck>=sliceZ);
}


static __global__ void buildLocalKernel(const int nlocal,
    const double *posRawX, const double *posRawY, const double *posRawZ, const int *typeRaw,
    double *posX, double *posY, double *posZ, int *type, int *index) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    posX[i] = posRawX[i];
    posY[i] = posRawY[i];
    posZ[i] = posRawZ[i];
    type[i] = typeRaw[i];
    index[i] = i;
}
template <int PRISM>
static __global__ void scanGhostKernel(const int nlocal,
    const float ax, const float ay, const float az,
    const float bx, const float by, const float bz,
    const float cx, const float cy, const float cz,
    const float abx, const float aby, const float abz,
    const float bcx, const float bcy, const float bcz,
    const float cax, const float cay, const float caz,
    const float abNorm, const float bcNorm, const float caNorm,
    const float px, const float py, const float pz,
    const int repX, const int repY, const int repZ,
    const double *posX, const double *posY, const double *posZ, const double rcut,
    int *inGhost) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const float x0 = (float)posX[i], y0 = (float)posY[i], z0 = (float)posZ[i];
    
    int rii = 0;
    for (int rk = -repZ; rk <= repZ; ++rk) for (int rj = -repY; rj <= repY; ++rj) for (int ri = -repX; ri <= repX; ++ri) {
        if (ri==0 && rj==0 && rk==0) continue;
        const int ii = rii*nlocal + i; ++rii;
        if (PRISM) {
            const float xi = x0 + (float)ri*ax + (float)rj*bx + (float)rk*cx;
            const float yi = y0 + (float)ri*ay + (float)rj*by + (float)rk*cy;
            const float zi = z0 + (float)ri*az + (float)rj*bz + (float)rk*cz;
            if ((ri>0 ? (((xi*bcx + yi*bcy + zi*bcz)/bcNorm - px) >= rcut) : ((-(xi*bcx + yi*bcy + zi*bcz)/bcNorm) >= rcut)) ||
                (rj>0 ? (((xi*cax + yi*cay + zi*caz)/caNorm - py) >= rcut) : ((-(xi*cax + yi*cay + zi*caz)/caNorm) >= rcut)) ||
                (rk>0 ? (((xi*abx + yi*aby + zi*abz)/abNorm - pz) >= rcut) : ((-(xi*abx + yi*aby + zi*abz)/abNorm) >= rcut))) {
                inGhost[ii] = 0;
            } else {
                inGhost[ii] = 1;
            }
        } else {
            const float xi = x0 + (float)ri*ax;
            const float yi = y0 + (float)rj*by;
            const float zi = z0 + (float)rk*cz;
            if ((ri>0 ? ((xi-px)>=rcut) : ((-xi)>=rcut)) ||
                (rj>0 ? ((yi-py)>=rcut) : ((-yi)>=rcut)) ||
                (rk>0 ? ((zi-pz)>=rcut) : ((-zi)>=rcut))) {
                inGhost[ii] = 0;
            } else {
                inGhost[ii] = 1;
            }
        }
    }
}
static __global__ void parcountGhostKernel(const int aBatchSize, const int nlocal,
    const int repX, const int repY, const int repZ,
    const int *inGhost, int *nghostPar) {
    
    const int idx = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (idx >= aBatchSize) return;
    
    const int nghostTotal = nlocal*((repX+repX+1)*(repY+repY+1)*(repZ+repZ+1) - 1);
    const int nslice = (nghostTotal + aBatchSize-1) / aBatchSize;
    int nghost_ = 0;
    for (int ii = 0; ii < nslice; ++ii) {
        const int i = ii*aBatchSize + idx;
        if (i >= nghostTotal) continue;
        if (inGhost[i]) ++nghost_;
    }
    nghostPar[idx] = nghost_;
}
static __global__ void indexGhostKernel(const int aBatchSize, const int nlocal,
    const int repX, const int repY, const int repZ,
    int *inGhost, const int *nghostPar) {
    
    const int idx = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (idx >= aBatchSize) return;
    
    const int start = nlocal + nghostPar[idx];
    const int nghostTotal = nlocal*((repX+repX+1)*(repY+repY+1)*(repZ+repZ+1) - 1);
    const int nslice = (nghostTotal + aBatchSize-1) / aBatchSize;
    int shift = 0;
    for (int ii = 0; ii < nslice; ++ii) {
        const int i = ii*aBatchSize + idx;
        if (i >= nghostTotal) continue;
        if (inGhost[i]) {
            inGhost[i] = start + shift;
            ++shift;
        } else {
            inGhost[i] = -1;
        }
    }
}
template <int PRISM>
static __global__ void buildGhostKernel(const int nlocal,
    const double ax, const double ay, const double az,
    const double bx, const double by, const double bz,
    const double cx, const double cy, const double cz,
    const int repX, const int repY, const int repZ,
    double *posX, double *posY, double *posZ, int *type, int *index, const int *inGhost) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const double x0 = posX[i], y0 = posY[i], z0 = posZ[i];
    const int type0 = type[i];
    
    int rii = 0;
    for (int rk = -repZ; rk <= repZ; ++rk) for (int rj = -repY; rj <= repY; ++rj) for (int ri = -repX; ri <= repX; ++ri) {
        if (ri==0 && rj==0 && rk==0) continue;
        const int j = inGhost[rii*nlocal + i]; ++rii;
        if (j < 0) continue;
        if (PRISM) {
            posX[j] = x0 + ri*ax + rj*bx + rk*cx;
            posY[j] = y0 + ri*ay + rj*by + rk*cy;
            posZ[j] = z0 + ri*az + rj*bz + rk*cz;
            type[j] = type0;
            index[j] = i;
        } else {
            posX[j] = x0 + ri*ax;
            posY[j] = y0 + rj*by;
            posZ[j] = z0 + rk*cz;
            type[j] = type0;
            index[j] = i;
        }
    }
}

template <int PRISM>
static int buildGhost(int aBlockSize, const int aBatchSize, const int nlocal,
    const double ax, const double ay, const double az,
    const double bx, const double by, const double bz,
    const double cx, const double cy, const double cz,
    const double abx, const double aby, const double abz,
    const double bcx, const double bcy, const double bcz,
    const double cax, const double cay, const double caz,
    const double abNorm, const double bcNorm, const double caNorm,
    const double px, const double py, const double pz,
    const int repX, const int repY, const int repZ,
    const double *posRawX, const double *posRawY, const double *posRawZ, const int *typeRaw, const double rcut,
    double *posX, double *posY, double *posZ, int *type, int *index,
    int *inGhost, int *nghostPar, int *nghostParCpu, int nghostCapacity, int *nghost) {
    
    const int tGridSize = (nlocal + aBlockSize-1) / aBlockSize;
    const int tGridSizeB = (aBatchSize + aBlockSize-1) / aBlockSize;
    
    cudaError_t tErr;
    buildLocalKernel<<<tGridSize, aBlockSize>>>(nlocal,
        posRawX, posRawY, posRawZ, typeRaw,
        posX, posY, posZ, type, index
    );
    
    if (repX==0 && repY==0 && repZ==0) {
        *nghost = 0;
        tErr = cudaDeviceSynchronize();
        if (tErr!=cudaSuccess) return (int)tErr;
        return cudaSuccess;
    }
    
    scanGhostKernel<PRISM><<<tGridSize, aBlockSize>>>(nlocal,
        (float)ax, (float)ay, (float)az, (float)bx, (float)by, (float)bz, (float)cx, (float)cy, (float)cz,
        (float)abx, (float)aby, (float)abz, (float)bcx, (float)bcy, (float)bcz,
        (float)cax, (float)cay, (float)caz, (float)abNorm, (float)bcNorm, (float)caNorm,
        (float)px, (float)py, (float)pz, repX, repY, repZ,
        posX, posY, posZ, (float)rcut,
        inGhost
    );
    parcountGhostKernel<<<tGridSizeB, aBlockSize>>>(aBatchSize, nlocal,
        repX, repY, repZ,
        inGhost, nghostPar+1
    );
    tErr = cudaDeviceSynchronize();
    if (tErr!=cudaSuccess) return (int)tErr;
    
    tErr = cudaMemcpy(nghostParCpu+1, nghostPar+1, aBatchSize*sizeof(int), cudaMemcpyDeviceToHost);
    if (tErr!=cudaSuccess) return (int)tErr;
    int nghost_ = 0;
    nghostParCpu[0] = 0;
    for (int i = 1; i <= aBatchSize; ++i) {
        nghost_ += nghostParCpu[i];
        nghostParCpu[i] = nghost_;
    }
    *nghost = nghost_;
    if (nghost_ > nghostCapacity) return cudaSuccess;
    
    tErr = cudaMemcpy(nghostPar, nghostParCpu, (aBatchSize+1)*sizeof(int), cudaMemcpyHostToDevice);
    if (tErr!=cudaSuccess) return (int)tErr;
    
    indexGhostKernel<<<tGridSizeB, aBlockSize>>>(aBatchSize, nlocal,
        repX, repY, repZ,
        inGhost, nghostPar
    );
    buildGhostKernel<PRISM><<<tGridSize, aBlockSize>>>(nlocal,
        ax, ay, az, bx, by, bz, cx, cy, cz,
        repX, repY, repZ,
        posX, posY, posZ, type, index,
        inGhost
    );
    tErr = cudaDeviceSynchronize();
    if (tErr!=cudaSuccess) return (int)tErr;
    
    return cudaSuccess;
}

template <int PRISM>
static __global__ void buildCellsKernel(const int nlocalghost,
    const float ax, const float ay, const float az,
    const float bx, const float by, const float bz,
    const float cx, const float cy, const float cz,
    const double *posX, const double *posY, const double *posZ,
    const int sliceX, const int sliceY, const int sliceZ,
    int **cells, int *cellSize, int localCellCapacity, int ghostCellCapacity) {
    
    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocalghost) return;
    
    float x = (float)posX[i], y = (float)posY[i], z = (float)posZ[i];
    if (PRISM) {
        toDirect(x, y, z, ax, ay, az, bx, by, bz, cx, cy, cz);
    } else {
        x /= ax; y /= by; z /= cz;
    }
    int ci = floor2int(x * (float)sliceX); ci = ci<-1 ? (-1) : (ci>sliceX ? sliceX : ci);
    int cj = floor2int(y * (float)sliceY); cj = cj<-1 ? (-1) : (cj>sliceY ? sliceY : cj);
    int ck = floor2int(z * (float)sliceZ); ck = ck<-1 ? (-1) : (ck>sliceZ ? sliceZ : ck);
    
    const int idx = cellIndex(sliceX, sliceY, sliceZ, ci, cj, ck);
    const int ji = atomicAdd(cellSize+idx, 1);
    const int cghost = cellGhost(sliceX, sliceY, sliceZ, ci, cj, ck);
    const int cellCap = cghost ? ghostCellCapacity : localCellCapacity;
    if (ji < cellCap) {
        cells[idx][ji] = i;
    }
}

template <int PRISM>
static __global__ void buildNlKernel(const int nlocal,
    const float ax, const float ay, const float az,
    const float bx, const float by, const float bz,
    const float cx, const float cy, const float cz,
    const double *posX, const double *posY, const double *posZ,
    const int sliceX, const int sliceY, const int sliceZ,
    const int **cells, const int *cellSize, const float rcutsq,
    int *nl, int *nlSize, const int nlCapacity) {

    const int i = (int)(blockIdx.x * blockDim.x + threadIdx.x);
    if (i >= nlocal) return;
    
    const float x0 = (float)posX[i], y0 = (float)posY[i], z0 = (float)posZ[i];
    float x = x0, y = y0, z = z0;
    if (PRISM) {
        toDirect(x, y, z, ax, ay, az, bx, by, bz, cx, cy, cz);
    } else {
        x /= ax; y /= by; z /= cz;
    }
    int ci0 = floor2int(x * (float)sliceX); ci0 = ci0<0 ? 0 : (ci0>=sliceX ? (sliceX-1) : ci0);
    int cj0 = floor2int(y * (float)sliceY); cj0 = cj0<0 ? 0 : (cj0>=sliceY ? (sliceY-1) : cj0);
    int ck0 = floor2int(z * (float)sliceZ); ck0 = ck0<0 ? 0 : (ck0>=sliceZ ? (sliceZ-1) : ck0);
    
    int nlsizei = 0;
    for (int ck = ck0-1; ck <= ck0+1; ++ck) for (int cj = cj0-1; cj <= cj0+1; ++cj) for (int ci = ci0-1; ci <= ci0+1; ++ci) {
        const int idx = cellIndex(sliceX, sliceY, sliceZ, ci, cj, ck);
        const int *cell = cells[idx];
        const int csize = cellSize[idx];
        for (int ji = 0; ji < csize; ++ji) {
            const int j = cell[ji];
            if (j == i) continue; // ghost will have new index here
            const float dx = (float)posX[j] - x0;
            const float dy = (float)posY[j] - y0;
            const float dz = (float)posZ[j] - z0;
            const float rsq = dx*dx + dy*dy + dz*dz;
            if (rsq >= rcutsq) continue;
            if (nlsizei < nlCapacity) {
                nl[(size_t)nlsizei*nlocal + i] = j;
            }
            ++nlsizei;
        }
    }
    nlSize[i] = nlsizei;
}

}


extern "C" {

JNIEXPORT jint JNICALL Java_jse_gpu_CudaNeighborListGetter_initPosTypeLmp0(
    JNIEnv *aEnv, jclass aClazz, jint nlocal, jint nghost,
    jdouble xlo, jdouble ylo, jdouble zlo, jlong posLmp, jlong pos, jlong posCpu,
    jlong typeLmp, jlong type, jlong typeCpu,
    jboolean sortByType, jint ntypes, jlong ilistCpu) {
    
    double **tPosLmp = (double **)(intptr_t)posLmp;
    double *rPos = (double *)(intptr_t)pos;
    double *rPosCpu = (double *)(intptr_t)posCpu;
    int *tTypeLmp = (int *)(intptr_t)typeLmp;
    int *rType = (int *)(intptr_t)type;
    int *rTypeCpu = (int *)(intptr_t)typeCpu;
    int *rIListCpu = (int *)(intptr_t)ilistCpu;
    
    const int nlocalghost = nlocal + nghost;
    if (!sortByType) {
        for (int i = 0; i < nlocalghost; ++i) {
            rIListCpu[i] = i;
            rTypeCpu[i] = tTypeLmp[i];
            rPosCpu[0L*nlocalghost + i] = tPosLmp[i][0] - xlo;
            rPosCpu[1L*nlocalghost + i] = tPosLmp[i][1] - ylo;
            rPosCpu[2L*nlocalghost + i] = tPosLmp[i][2] - zlo;
        }
        cudaError_t tErr;
        tErr = cudaMemcpy(rPos, rPosCpu, 3L*nlocalghost*sizeof(double), cudaMemcpyHostToDevice);
        if (tErr!=cudaSuccess) return (int)tErr;
        tErr = cudaMemcpy(rType, rTypeCpu, nlocalghost*sizeof(int), cudaMemcpyHostToDevice);
        return tErr;
    }
    int ii = 0;
    for (int t = 1; t <= ntypes; ++t) {
        for (int i = 0; i < nlocal; ++i) {
            const int ti = tTypeLmp[i];
            if (ti == t) {
                rIListCpu[ii] = i;
                rTypeCpu[ii] = ti;
                rPosCpu[0L*nlocalghost + ii] = tPosLmp[i][0] - xlo;
                rPosCpu[1L*nlocalghost + ii] = tPosLmp[i][1] - ylo;
                rPosCpu[2L*nlocalghost + ii] = tPosLmp[i][2] - zlo;
                ++ii;
            }
        }
    }
    if (ii != nlocal) return cudaErrorInvalidValue;
    for (int i = nlocal; i < nlocalghost; ++i) {
            rIListCpu[i] = i;
            rTypeCpu[i] = tTypeLmp[i];
            rPosCpu[0L*nlocalghost + i] = tPosLmp[i][0] - xlo;
            rPosCpu[1L*nlocalghost + i] = tPosLmp[i][1] - ylo;
            rPosCpu[2L*nlocalghost + i] = tPosLmp[i][2] - zlo;
    }
    cudaError_t tErr;
    tErr = cudaMemcpy(rPos, rPosCpu, 3L*nlocalghost*sizeof(double), cudaMemcpyHostToDevice);
    if (tErr!=cudaSuccess) return (int)tErr;
    tErr = cudaMemcpy(rType, rTypeCpu, nlocalghost*sizeof(int), cudaMemcpyHostToDevice);
    return tErr;
}

JNIEXPORT jint JNICALL Java_jse_gpu_CudaNeighborListGetter_initCells0(
    JNIEnv *aEnv, jclass aClazz, jint sliceX, jint sliceY, jint sliceZ,
    jlong cellsTot, jlong cells, jlong cellsCpu,
    jint localCellCapacity, jint ghostCellCapacity) {
    
    int *tCellsPtr = (int *)(intptr_t)cellsTot;
    int **rCellsCpu = (int **)(intptr_t)cellsCpu;
    
    for (int ck = -1; ck <= sliceZ; ++ck) for (int cj = -1; cj <= sliceY; ++cj) for (int ci = -1; ci <= sliceX; ++ci) {
        const int idx = JSE_CUDANL::cellIndex(sliceX, sliceY, sliceZ, ci, cj, ck);
        rCellsCpu[idx] = tCellsPtr;
        const int cellCap = JSE_CUDANL::cellGhost(sliceX, sliceY, sliceZ, ci, cj, ck) ? ghostCellCapacity : localCellCapacity;
        tCellsPtr += cellCap;
    }
    
    cudaError_t tErr = cudaMemcpy((int **)(intptr_t)cells, rCellsCpu, (sliceX+2)*(sliceY+2)*(sliceZ+2)*sizeof(int *), cudaMemcpyHostToDevice);
    return tErr;
}


JNIEXPORT jint JNICALL Java_jse_gpu_CudaNeighborListGetter_buildGhost0(
    JNIEnv *aEnv, jclass aClazz, jint aBlockSize, jint aBatchSize, jint nlocal,
    jboolean aPrism, jdouble ax, jdouble ay, jdouble az,
    jdouble bx, jdouble by, jdouble bz, jdouble cx, jdouble cy, jdouble cz,
    jdouble abx, jdouble aby, jdouble abz, jdouble bcx, jdouble bcy, jdouble bcz,
    jdouble cax, jdouble cay, jdouble caz, jdouble abNorm, jdouble bcNorm, jdouble caNorm,
    jdouble px, jdouble py, jdouble pz, jint repX, jint repY, jint repZ,
    jlong posRawX, jlong posRawY, jlong posRawZ, jlong typeRaw, jdouble rcut,
    jlong posX, jlong posY, jlong posZ, jlong type, jlong index,
    jlong inGhost, jlong nghostPar, jlong nghostParCpu, jint nghostCapacity, jlong nghost) {
    
    if (aPrism) {
        return (jint)JSE_CUDANL::buildGhost<JNI_TRUE>(aBlockSize, aBatchSize, nlocal,
            ax, ay, az, bx, by, bz, cx, cy, cz,
            abx, aby, abz, bcx, bcy, bcz, cax, cay, caz,
            abNorm, bcNorm, caNorm, px, py, pz, repX, repY, repZ,
            (double *)(intptr_t)posRawX, (double *)(intptr_t)posRawY, (double *)(intptr_t)posRawZ,
            (int *)(intptr_t)typeRaw, rcut,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ, (int *)(intptr_t)type, (int *)(intptr_t)index,
            (int *)(intptr_t)inGhost, (int *)(intptr_t)nghostPar, (int *)(intptr_t)nghostParCpu, nghostCapacity, (int *)(intptr_t)nghost
        );
    } else {
        return (jint)JSE_CUDANL::buildGhost<JNI_FALSE>(aBlockSize, aBatchSize, nlocal,
            ax, ay, az, bx, by, bz, cx, cy, cz,
            abx, aby, abz, bcx, bcy, bcz, cax, cay, caz,
            abNorm, bcNorm, caNorm, px, py, pz, repX, repY, repZ,
            (double *)(intptr_t)posRawX, (double *)(intptr_t)posRawY, (double *)(intptr_t)posRawZ,
            (int *)(intptr_t)typeRaw, rcut,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ, (int *)(intptr_t)type, (int *)(intptr_t)index,
            (int *)(intptr_t)inGhost, (int *)(intptr_t)nghostPar, (int *)(intptr_t)nghostParCpu, nghostCapacity, (int *)(intptr_t)nghost
        );
    }
}

JNIEXPORT int JNICALL Java_jse_gpu_CudaNeighborListGetter_buildCells0(
    JNIEnv *aEnv, jclass aClazz, jint aBlockSize, jint nlocal, jint nghost,
    jboolean aPrism, jdouble ax, jdouble ay, jdouble az,
    jdouble bx, jdouble by, jdouble bz, jdouble cx, jdouble cy, jdouble cz,
    jlong posX, jlong posY, jlong posZ,
    jint sliceX, jint sliceY, jint sliceZ,
    jlong cells, jlong cellSize, jlong cellSizeCpu,
    jint localCellCapacity, jint ghostCellCapacity,
    jlong localCellMax, jlong ghostCellMax) {
    
    const int nlocalghost = nlocal + nghost;
    const int tGridSize = (nlocalghost + aBlockSize-1) / aBlockSize;
    
    int *tCellSize = (int *)(intptr_t)cellSize;
    int *tCellSizeCpu = (int *)(intptr_t)cellSizeCpu;
    
    cudaError_t tErr;
    tErr = cudaMemset(tCellSize, 0, (sliceX+2)*(sliceY+2)*(sliceZ+2)*sizeof(int));
    if (tErr!=cudaSuccess) return (int)tErr;
    
    if (aPrism) {
        JSE_CUDANL::buildCellsKernel<JNI_TRUE><<<tGridSize, (int)aBlockSize>>>(nlocalghost,
            (float)ax, (float)ay, (float)az, (float)bx, (float)by, (float)bz, (float)cx, (float)cy, (float)cz,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ,
            (int)sliceX, (int)sliceY, (int)sliceZ,
            (int **)(intptr_t)cells, tCellSize, (int)localCellCapacity, (int)ghostCellCapacity
        );
    } else {
        JSE_CUDANL::buildCellsKernel<JNI_FALSE><<<tGridSize, (int)aBlockSize>>>(nlocalghost,
            (float)ax, (float)ay, (float)az, (float)bx, (float)by, (float)bz, (float)cx, (float)cy, (float)cz,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ,
            (int)sliceX, (int)sliceY, (int)sliceZ,
            (int **)(intptr_t)cells, tCellSize, (int)localCellCapacity, (int)ghostCellCapacity
        );
    }
    tErr = cudaDeviceSynchronize();
    if (tErr!=cudaSuccess) return (int)tErr;
    
    tErr = cudaMemcpy(tCellSizeCpu, tCellSize, (sliceX+2)*(sliceY+2)*(sliceZ+2)*sizeof(int), cudaMemcpyDeviceToHost);
    if (tErr!=cudaSuccess) return (int)tErr;
    
    int rLocalCellMax = 0, rGhostCellMax = 0;
    for (int ck = -1; ck <= sliceZ; ++ck) for (int cj = -1; cj <= sliceY; ++cj) for (int ci = -1; ci <= sliceX; ++ci) {
        const int idx = JSE_CUDANL::cellIndex(sliceX, sliceY, sliceZ, ci, cj, ck);
        const int cellSizei = tCellSizeCpu[idx];
        if (JSE_CUDANL::cellGhost(sliceX, sliceY, sliceZ, ci, cj, ck)) {
            if (cellSizei > rGhostCellMax) rGhostCellMax = cellSizei;
        } else {
            if (cellSizei > rLocalCellMax) rLocalCellMax = cellSizei;
        }
    }
    *((int *)(intptr_t)localCellMax) = rLocalCellMax;
    *((int *)(intptr_t)ghostCellMax) = rGhostCellMax;
    
    return cudaSuccess;
}

JNIEXPORT int JNICALL Java_jse_gpu_CudaNeighborListGetter_buildNl0(
    JNIEnv *aEnv, jclass aClazz, jint aBlockSize, jint nlocal, jint nghost,
    jboolean aPrism, jdouble ax, jdouble ay, jdouble az,
    jdouble bx, jdouble by, jdouble bz, jdouble cx, jdouble cy, jdouble cz,
    jlong posX, jlong posY, jlong posZ,
    jint sliceX, jint sliceY, jint sliceZ,
    jlong cells, jlong cellSize, jdouble rcutsq,
    jlong nl, jlong nlSize, jlong nlSizeCpu, jint nlCapacity, jlong nlMax) {
    
    const int tGridSize = (nlocal + aBlockSize-1) / aBlockSize;
    
    int *tNlSize = (int *)(intptr_t)nlSize;
    int *tNlSizeCpu = (int *)(intptr_t)nlSizeCpu;
    
    cudaError_t tErr;
    tErr = cudaMemset(tNlSize, 0, nlocal*sizeof(int));
    if (tErr!=cudaSuccess) return (int)tErr;
    
    if (aPrism) {
        JSE_CUDANL::buildNlKernel<JNI_TRUE><<<tGridSize, (int)aBlockSize>>>(nlocal,
            (float)ax, (float)ay, (float)az, (float)bx, (float)by, (float)bz, (float)cx, (float)cy, (float)cz,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ,
            (int)sliceX, (int)sliceY, (int)sliceZ,
            (const int **)(intptr_t)cells, (int *)(intptr_t)cellSize, rcutsq,
            (int *)(intptr_t)nl, tNlSize, (int)nlCapacity
        );
    } else {
        JSE_CUDANL::buildNlKernel<JNI_FALSE><<<tGridSize, (int)aBlockSize>>>(nlocal,
            (float)ax, (float)ay, (float)az, (float)bx, (float)by, (float)bz, (float)cx, (float)cy, (float)cz,
            (double *)(intptr_t)posX, (double *)(intptr_t)posY, (double *)(intptr_t)posZ,
            (int)sliceX, (int)sliceY, (int)sliceZ,
            (const int **)(intptr_t)cells, (int *)(intptr_t)cellSize, rcutsq,
            (int *)(intptr_t)nl, tNlSize, (int)nlCapacity
        );
    }
    tErr = cudaDeviceSynchronize();
    if (tErr!=cudaSuccess) return (int)tErr;
    
    tErr = cudaMemcpy(tNlSizeCpu, tNlSize, nlocal*sizeof(int), cudaMemcpyDeviceToHost);
    if (tErr!=cudaSuccess) return (int)tErr;
    
    int rNlMax = 0;
    for (int idx = 0; idx < nlocal; ++idx) {
        const int nlSizei = tNlSizeCpu[idx];
        if (nlSizei > rNlMax) rNlMax = nlSizei;
    }
    *((int *)(intptr_t)nlMax) = rNlMax;
    
    return cudaSuccess;
}

}
