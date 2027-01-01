package jse.gpu;

import jse.atom.IBox;
import jse.atom.XYZ;
import jse.clib.Compiler;
import jse.clib.JNIUtil;
import jse.clib.NVCC;
import jse.code.IO;
import jse.code.OS;
import jse.code.UT;
import jse.code.timer.AccumulatedTimer;
import jse.cptr.*;
import jse.lmp.LmpPlugin;
import jse.math.MathEX;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

import static jse.code.CS.VERSION_NUMBER;
import static jse.code.Conf.VERSION_MASK;
import static jse.code.OS.JAVA_HOME;

/**
 * 基于 JNI 调用 cuda 实现的高效近邻列表获取器，用于最大限度提高 GPU 上的效率。
 * <p>
 * 目前实现主要针对 LAMMPS 已有的信息和数据格式设计
 * <p>
 * 由于 GPU 的并行性要求缓存所有的近邻，因此这里采用需要更少内存/显存的格式，并可以和 LAMMPS 一致
 *
 * @author liqa
 */
@ApiStatus.Experimental
public class CudaNeighborListGetter implements AutoCloseable {
    public final static class InitHelper {
        private static volatile boolean INITIALIZED = false;
        /** @return {@link CudaNeighborListGetter} 相关的 JNI 库是否已经初始化完成 */
        public static boolean initialized() {return INITIALIZED;}
        /** 初始化 {@link CudaNeighborListGetter} 相关的 JNI 库 */
        @SuppressWarnings("ResultOfMethodCallIgnored")
        public static void init() {
            if (!INITIALIZED) String.valueOf(INIT_FLAG_);
        }
    }
    
    public final static class Conf {
        /**
         * 自定义 cudanl 中使用的 block_size 值，这可能会影响速度；
         * 默认为 {@code 256}
         */
        public static int BLOCKSIZE = OS.envI("JSE_CUDANL_BLOCKSIZE", 256);
        
        /**
         * 自定义 cudanl 中构建 ghost 中使用的并行 batch_size，这可能会影响速度；
         * 默认为 {@code 4096}
         */
        public static int BATCHSIZE = OS.envI("JSE_CUDANL_BATCHSIZE", 4096);
        
        /**
         * 自定义构建 cudanl 的 cmake 参数设置，
         * 会在构建时使用 -D ${key}=${value} 传入
         */
        public final static Map<String, String> CMAKE_SETTING = OS.envMap("JSE_CMAKE_SETTING_CUDANL");
        
        /**
         * 自定义构建 cudanl 时使用的编译器，
         * cmake 有时不能自动检测到希望使用的编译器
         * <p>
         * 也可使用环境变量 {@code JSE_CMAKE_CXX_COMPILER_CUDANL} 来设置
         */
        public static @Nullable String CMAKE_CXX_COMPILER = OS.env("JSE_CMAKE_CXX_COMPILER_CUDANL", jse.code.Conf.CMAKE_CXX_COMPILER);
        /**
         * 自定义构建 cudanl 时使用的编译器，
         * cmake 有时不能自动检测到希望使用的编译器
         * <p>
         * 也可使用环境变量 {@code JSE_CMAKE_CXX_FLAGS_CUDANL} 来设置
         */
        public static @Nullable String CMAKE_CXX_FLAGS = OS.env("JSE_CMAKE_CXX_FLAGS_CUDANL", jse.code.Conf.CMAKE_CXX_FLAGS);
        /**
         * 自定义构建 cudanl 时使用的编译器，
         * cmake 有时不能自动检测到希望使用的编译器
         * <p>
         * 也可使用环境变量 {@code JSE_CMAKE_CUDA_COMPILER_CUDANL} 来设置
         */
        public static @Nullable String CMAKE_CUDA_COMPILER = OS.env("JSE_CMAKE_CUDA_COMPILER_CUDANL");
        /**
         * 自定义构建 cudanl 时使用的编译器，
         * cmake 有时不能自动检测到希望使用的编译器
         * <p>
         * 也可使用环境变量 {@code JSE_CMAKE_CUDA_FLAGS_CUDANL} 来设置
         */
        public static @Nullable String CMAKE_CUDA_FLAGS = OS.env("JSE_CMAKE_CUDA_FLAGS_CUDANL");
        /**
         * 自定义构建 cudanl 时的 cuda 架构，用于覆盖默认的 75
         * <p>
         * 也可使用环境变量 {@code JSE_CMAKE_CUDA_ARCHITECTURES_CUDANL} 来设置
         */
        public static @Nullable String CMAKE_CUDA_ARCHITECTURES = OS.env("JSE_CMAKE_CUDA_ARCHITECTURES_CUDANL");
    }
    
    /** 近邻构建预留的一个内置冗余 skin，让内部可以保持快速的单精度构建并尽可能保证近邻列表本身不缺失（会导致近邻列表略大于请求截断半径）*/
    public final static double RESERVED_SKIN = 0.1;
    
    /** 当前 {@link CudaNeighborListGetter} JNI 库所在的文件夹路径，结尾一定存在 {@code '/'} */
    public final static String LIB_DIR;
    /** 当前 {@link CudaNeighborListGetter} JNI 库的路径 */
    public final static String LIB_PATH;
    private final static String[] SRC_NAME = {
          "jse_gpu_CudaNeighborListGetter.cu"
        , "jse_gpu_CudaNeighborListGetter.h"
    };
    
    private static final boolean INIT_FLAG_;
    static {
        InitHelper.INITIALIZED = true;
        INIT_FLAG_ = true;
        // 依赖 CudaCore
        CudaCore.InitHelper.init();
        
        boolean[] tUserLib = {true};
        LIB_DIR = OS.findValidLibPath(
            "gpu/nl/" +
            UT.Code.uniqueID(OS.OS_NAME, Compiler.EXE_PATH, NVCC.EXE_PATH, JAVA_HOME, VERSION_NUMBER, VERSION_MASK,
                             Conf.CMAKE_CXX_COMPILER, Conf.CMAKE_CXX_FLAGS, Conf.CMAKE_CUDA_COMPILER, Conf.CMAKE_CUDA_FLAGS,
                             Conf.CMAKE_CUDA_ARCHITECTURES, Conf.CMAKE_SETTING) + "/", tUserLib);
        
        LIB_PATH = new JNIUtil.LibBuilder("cudanl", "CUDA_NL", LIB_DIR, Conf.CMAKE_SETTING)
            .setSrc("cudanl", SRC_NAME)
            .setEnvChecker(NVCC::printInfo) // 在这里输出 nvcc 信息，保证只在第一次构建时输出一次；可能存在和 cmake 检测不一致的问题
            .setCmakeCxxCompiler(Conf.CMAKE_CXX_COMPILER).setCmakeCxxFlags(Conf.CMAKE_CXX_FLAGS)
            .setCmakeCudaCompiler(Conf.CMAKE_CUDA_COMPILER).setCmakeCudaFlags(Conf.CMAKE_CUDA_FLAGS)
            .setCmakeCudaArch(Conf.CMAKE_CUDA_ARCHITECTURES)
            .get();
        // 设置库路径，这里直接使用 System.load
        System.load(IO.toAbsolutePath(LIB_PATH));
    }
    
    /// OOP sutffs
    private final double mRCut, mRCutSq;
    private final boolean mSortByType;
    private final PointerManager mPtrMng;
    private final CudaPointer mCells;
    private final AnyCPointer mCellsCpu;
    private final IntCudaPointer mCellTot, mCellSize, mNlIdx, mNlSize;
    private final IntCPointer mCellSizeCpu, mNlSizeCpu;
    private int mNGhostCapacity = -1, mLocalCellCapacity = -1, mGhostCellCapacity = -1, mNlCapacity = -1;
    private final IntCPointer mLocalCellMax, mGhostCellMax, mNlMax;
    private final IntCPointer mNLocal, mNGhost;
    private final IntCudaPointer mInGhost, mNGhostPar;
    private final IntCPointer mNGhostParCpu;
    
    private DoubleCudaPointer mPosX = null, mPosY = null, mPosZ = null;
    private DoubleCPointer mPosCpu = null;
    private IntCudaPointer mType = null, mIndex = null;
    private IntCPointer mTypeCpu = null, mIListSortCpu = null;
    
    public CudaNeighborListGetter(double aRCut, boolean aSortByType) throws CudaException {
        mRCut = aRCut + RESERVED_SKIN;
        mRCutSq = mRCut*mRCut;
        mSortByType = aSortByType;
        mPtrMng = new PointerManager();
        
        mCells = mPtrMng.newCudaPointer(0);
        mCellsCpu = mPtrMng.newAnyCPointer();
        mCellTot = mPtrMng.newIntCudaPointer();
        mCellSize = mPtrMng.newIntCudaPointer();
        mCellSizeCpu = mPtrMng.newIntCPointer();
        mNlIdx = mPtrMng.newIntCudaPointer();
        mNlSize = mPtrMng.newIntCudaPointer();
        mNlSizeCpu = mPtrMng.newIntCPointer();
        mLocalCellMax = mPtrMng.newIntCPointer(1);
        mGhostCellMax = mPtrMng.newIntCPointer(1);
        mNlMax = mPtrMng.newIntCPointer(1);
        mNLocal = mPtrMng.newIntCPointer(1);
        mNGhost = mPtrMng.newIntCPointer(1);
        mInGhost = mPtrMng.newIntCudaPointer();
        mNGhostPar = mPtrMng.newIntCudaPointer();
        mNGhostParCpu = mPtrMng.newIntCPointer();
    }
    public CudaNeighborListGetter(double aRCut) throws CudaException {
        this(aRCut, false);
    }
    public final static int MAX_SLICE = 512;
    private int mSliceX = 0, mSliceY = 0, mSliceZ = 0;
    private boolean mPbcX = true, mPbcY = true, mPbcZ = true;
    private boolean mPrism = false;
    private final XYZ mA = new XYZ(), mB = new XYZ(), mC = new XYZ();
    private final XYZ mBC = new XYZ(), mCA = new XYZ(), mAB = new XYZ();
    private double mBCNorm = Double.NaN, mCANorm = Double.NaN, mABNorm = Double.NaN;
    private double mVolume = Double.NaN;
    private final XYZ mPlaneXYZ = new XYZ(); // 表示三个方向的模拟盒平面之间的距离，用于确定 cell 需要分划的份数
    
    @Override public void close() {
        mPtrMng.close();
    }
    
    void initBox(double ax, double ay, double az,
                 double bx, double by, double bz,
                 double cx, double cy, double cz,
                 boolean pbcX, boolean pbcY, boolean pbcZ) {
        mPbcX = pbcX; mPbcY = pbcY; mPbcZ = pbcZ;
        mPrism = true;
        mA.setXYZ(ax, ay, az);
        mB.setXYZ(bx, by, bz);
        mC.setXYZ(cx, cy, cz);
        mVolume = mA.mixed(mB, mC);
        
        mB.cross2dest(mC, mBC);
        mC.cross2dest(mA, mCA);
        mA.cross2dest(mB, mAB);
        mBCNorm = mBC.norm();
        mCANorm = mCA.norm();
        mABNorm = mAB.norm();
        mPlaneXYZ.setXYZ(
            mA.dot(mBC) / mBCNorm,
            mB.dot(mCA) / mCANorm,
            mC.dot(mAB) / mABNorm
        );
        
        mSliceX = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(mPlaneXYZ.mX/mRCut));
        mSliceY = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(mPlaneXYZ.mY/mRCut));
        mSliceZ = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(mPlaneXYZ.mZ/mRCut));
    }
    void initBox(double x, double y, double z, boolean pbcX, boolean pbcY, boolean pbcZ) {
        mPbcX = pbcX; mPbcY = pbcY; mPbcZ = pbcZ;
        mPrism = false;
        mA.setXYZ(x, 0, 0);
        mB.setXYZ(0, y, 0);
        mC.setXYZ(0, 0, z);
        mVolume = x*y*z;
        
        mB.cross2dest(mC, mBC);
        mC.cross2dest(mA, mCA);
        mA.cross2dest(mB, mAB);
        mBCNorm = mBC.norm();
        mCANorm = mCA.norm();
        mABNorm = mAB.norm();
        mPlaneXYZ.setXYZ(mA.mX, mB.mY, mC.mZ);
        
        mSliceX = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(x/mRCut));
        mSliceY = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(y/mRCut));
        mSliceZ = MathEX.Code.toRange(1, MAX_SLICE, MathEX.Code.floor2int(z/mRCut));
    }
    
    void initGhost(int nlocal) throws CudaException {
        double tGhostSurface = 0.0;
        if (mPbcX) tGhostSurface += mBCNorm;
        if (mPbcY) tGhostSurface += mCANorm;
        if (mPbcZ) tGhostSurface += mABNorm;
        final int tNGhostCap = MathEX.Code.round2int((tGhostSurface*mRCut*2.0)/mVolume * nlocal) + 1;
        if (tNGhostCap > mNGhostCapacity) {
            mNGhostCapacity = MathEX.Code.ceil2int(tNGhostCap*1.5);
        }
        mPtrMng.ensureCapacity(mPosX, (nlocal+mNGhostCapacity));
        mPtrMng.ensureCapacity(mPosY, (nlocal+mNGhostCapacity));
        mPtrMng.ensureCapacity(mPosZ, (nlocal+mNGhostCapacity));
        mPtrMng.ensureCapacity(mType, (nlocal+mNGhostCapacity));
        mPtrMng.ensureCapacity(mIndex, (nlocal+mNGhostCapacity));
    }
    void buildGhost(int nlocal, DoubleCudaPointer aPosRawX, DoubleCudaPointer aPosRawY, DoubleCudaPointer aPosRawZ, IntCudaPointer aTypeRaw) throws CudaException {
        final int tRepX = mPbcX ? MathEX.Code.ceil2int(mRCut/mPlaneXYZ.mX) : 0;
        final int tRepY = mPbcY ? MathEX.Code.ceil2int(mRCut/mPlaneXYZ.mY) : 0;
        final int tRepZ = mPbcZ ? MathEX.Code.ceil2int(mRCut/mPlaneXYZ.mZ) : 0;
        if (mPbcX || mPbcY || mPbcZ) {
            mPtrMng.ensureCapacity(mInGhost, (long)nlocal * ((long)(tRepX+tRepX+1)*(tRepY+tRepY+1)*(tRepZ+tRepZ+1) - 1L));
        }
        mPtrMng.ensureCapacity(mNGhostPar, Conf.BATCHSIZE + 1);
        mPtrMng.ensureCapacity(mNGhostParCpu, Conf.BATCHSIZE + 1);
        int tCode = buildGhost0(
            Conf.BLOCKSIZE, Conf.BATCHSIZE, nlocal, mPrism, mA.mX, mA.mY, mA.mZ,
            mB.mX, mB.mY, mB.mZ, mC.mX, mC.mY, mC.mZ,
            mAB.mX, mAB.mY, mAB.mZ, mBC.mX, mBC.mY, mBC.mZ,
            mCA.mX, mCA.mY, mCA.mZ, mABNorm, mBCNorm, mCANorm,
            mPlaneXYZ.mX, mPlaneXYZ.mY, mPlaneXYZ.mZ, tRepX, tRepY, tRepZ,
            aPosRawX.ptr_(), aPosRawY.ptr_(), aPosRawZ.ptr_(), aTypeRaw.ptr_(), mRCut,
            mPosX.ptr_(), mPosY.ptr_(), mPosZ.ptr_(), mType.ptr_(), mIndex.ptr_(),
            mInGhost.ptr_(), mNGhostPar.ptr_(), mNGhostParCpu.ptr_(), mNGhostCapacity, mNGhost.ptr_()
        );
        CudaCore.cudaExceptionCheck(tCode);
    }
    void validGhost(int nlocal, DoubleCudaPointer aPosRawX, DoubleCudaPointer aPosRawY, DoubleCudaPointer aPosRawZ, IntCudaPointer aTypeRaw) throws CudaException {
        // 检测是否 ghost 大小存在超出，超出后需要重新构建
        int nghost = mNGhost.get();
        if (nghost > mNGhostCapacity) {
            mNGhostCapacity = MathEX.Code.ceil2int(nghost*1.25);
            mPtrMng.ensureCapacity(mPosX, (nlocal+mNGhostCapacity), false);
            mPtrMng.ensureCapacity(mPosY, (nlocal+mNGhostCapacity), false);
            mPtrMng.ensureCapacity(mPosZ, (nlocal+mNGhostCapacity), false);
            mPtrMng.ensureCapacity(mType, (nlocal+mNGhostCapacity), false);
            mPtrMng.ensureCapacity(mIndex, (nlocal+mNGhostCapacity), false);
            buildGhost(nlocal, aPosRawX, aPosRawY, aPosRawZ, aTypeRaw);
        }
    }
    
    void initCells(int nlocal, int nghost) throws CudaException {
        final int tCellCount = (mSliceX+2)*(mSliceY+2)*(mSliceZ+2);
        final int tLocalCellCount = mSliceX*mSliceY*mSliceZ;
        final int tGhostCellCount = tCellCount-tLocalCellCount;
        final int tLocalCap = MathEX.Code.ceil2int(nlocal / (double)tLocalCellCount);
        final int tGhostCap = MathEX.Code.ceil2int(nghost / (double)tGhostCellCount);
        if (tLocalCap>mLocalCellCapacity || tGhostCap>mGhostCellCapacity) {
            if (tLocalCap>mLocalCellCapacity) mLocalCellCapacity = MathEX.Code.ceil2int(tLocalCap*1.5);
            if (tGhostCap>mGhostCellCapacity) mGhostCellCapacity = MathEX.Code.ceil2int(tGhostCap*2.0);
        }
        mPtrMng.ensureCapacity(mCellTot, (long)tLocalCellCount*mLocalCellCapacity + (long)tGhostCellCount*mGhostCellCapacity, false);
        mPtrMng.ensureCapacity(mCellSize, tCellCount);
        mPtrMng.ensureCapacity(mCellSizeCpu, tCellCount);
        mPtrMng.ensureCapacity(mCells, tCellCount*AnyCPointer.TYPE_SIZE);
        mPtrMng.ensureCapacity(mCellsCpu, tCellCount);
        int tCode = initCells0(
            mSliceX, mSliceY, mSliceZ,
            mCellTot.ptr_(), mCells.ptr_(), mCellsCpu.ptr_(),
            mLocalCellCapacity, mGhostCellCapacity
        );
        CudaCore.cudaExceptionCheck(tCode);
    }
    void buildCells(int nlocal, int nghost) throws CudaException {
        int tCode = buildCells0(
            Conf.BLOCKSIZE, nlocal, nghost, mPrism, mA.mX, mA.mY, mA.mZ,
            mB.mX, mB.mY, mB.mZ, mC.mX, mC.mY, mC.mZ,
            mPosX.ptr_(), mPosY.ptr_(), mPosZ.ptr_(),
            mSliceX, mSliceY, mSliceZ,
            mCells.ptr_(), mCellSize.ptr_(), mCellSizeCpu.ptr_(),
            mLocalCellCapacity, mGhostCellCapacity,
            mLocalCellMax.ptr_(), mGhostCellMax.ptr_()
        );
        CudaCore.cudaExceptionCheck(tCode);
    }
    void validCells(int nlocal, int nghost) throws CudaException {
        // 检测是否 cell 大小存在超出，超出后需要重新构建
        int tLocalCellMax = mLocalCellMax.get();
        int tGhostCellMax = mGhostCellMax.get();
        if (tLocalCellMax>mLocalCellCapacity || tGhostCellMax>mGhostCellCapacity) {
            if (tLocalCellMax>mLocalCellCapacity) mLocalCellCapacity = MathEX.Code.ceil2int(tLocalCellMax*1.25);
            if (tGhostCellMax>mGhostCellCapacity) mGhostCellCapacity = MathEX.Code.ceil2int(tGhostCellMax*1.25);
            final int tLocalCellCount = mSliceX*mSliceY*mSliceZ;
            final int tGhostCellCount = (mSliceX+2)*(mSliceY+2)*(mSliceZ+2)-tLocalCellCount;
            mPtrMng.ensureCapacity(mCellTot, (long)tLocalCellCount*mLocalCellCapacity + (long)tGhostCellCount*mGhostCellCapacity, false);
            int tCode = initCells0(
                mSliceX, mSliceY, mSliceZ,
                mCellTot.ptr_(), mCells.ptr_(), mCellsCpu.ptr_(),
                mLocalCellCapacity, mGhostCellCapacity
            );
            CudaCore.cudaExceptionCheck(tCode);
            buildCells(nlocal, nghost);
        }
    }
    
    void initNl(int nlocal) throws CudaException {
        final int tNlCap = MathEX.Code.ceil2int(nlocal/mVolume * mRCut*mRCut*mRCut * (4.0/3.0*MathEX.PI));
        if (tNlCap > mNlCapacity) {
            mNlCapacity = MathEX.Code.ceil2int(tNlCap*1.25);
        }
        mPtrMng.ensureCapacity(mNlIdx, (long)nlocal*mNlCapacity, false);
        mPtrMng.ensureCapacity(mNlSize, nlocal);
        mPtrMng.ensureCapacity(mNlSizeCpu, nlocal);
    }
    void buildNl(int nlocal, int nghost) throws CudaException {
        int tCode = buildNl0(
            Conf.BLOCKSIZE, nlocal, nghost, mPrism, mA.mX, mA.mY, mA.mZ,
            mB.mX, mB.mY, mB.mZ, mC.mX, mC.mY, mC.mZ,
            mPosX.ptr_(), mPosY.ptr_(), mPosZ.ptr_(),
            mSliceX, mSliceY, mSliceZ,
            mCells.ptr_(), mCellSize.ptr_(), mRCutSq,
            mNlIdx.ptr_(), mNlSize.ptr_(), mNlSizeCpu.ptr_(), mNlCapacity, mNlMax.ptr_()
        );
        CudaCore.cudaExceptionCheck(tCode);
    }
    void validNl(int nlocal, int nghost) throws CudaException {
        // 检测是否 nl 大小存在超出，超出后需要重新构建
        int tNlMax = mNlMax.get();
        if (tNlMax > mNlCapacity) {
            mNlCapacity = MathEX.Code.ceil2int(tNlMax*1.25);
            mPtrMng.ensureCapacity(mNlIdx, (long)nlocal*mNlCapacity, false);
            buildNl(nlocal, nghost);
        }
    }
    
    
    public DoubleCudaPointer posX() {
        return mPosX;
    }
    public DoubleCudaPointer posY() {
        return mPosY;
    }
    public DoubleCudaPointer posZ() {
        return mPosZ;
    }
    public IntCudaPointer type() {
        return mType;
    }
    public IntCudaPointer index() {
        return mIndex;
    }
    public IntCudaPointer nlIdx() {
        return mNlIdx;
    }
    public IntCudaPointer nlSize() {
        return mNlSize;
    }
    public int nlMax() {
        return mNlMax.get();
    }
    public int nlocal() {
        return mNLocal.get();
    }
    public int nghost() {
        return mNGhost.get();
    }
    public IntCPointer ilistSort() {
        return mIListSortCpu;
    }
    
    private final AccumulatedTimer mCopyTimer = new AccumulatedTimer(), mGhostTimer = new AccumulatedTimer();
    private final AccumulatedTimer mCellTimer = new AccumulatedTimer(), mNlTimer = new AccumulatedTimer();
    public double copyTime() {
        return mCopyTimer.get();
    }
    public double ghostTime() {
        return mGhostTimer.get();
    }
    public double cellTime() {
        return mCellTimer.get();
    }
    public double nlTime() {
        return mNlTimer.get();
    }
    public void resetTimer() {
        mCopyTimer.reset();
        mGhostTimer.reset();
        mCellTimer.reset();
        mNlTimer.reset();
    }
    
    public void buildLmp(LmpPlugin.Pair aPair) throws CudaException {
        if (mPosX == null) mPosX = mPtrMng.newDoubleCudaPointer();
        if (mPosCpu == null) mPosCpu = mPtrMng.newDoubleCPointer();
        if (mType == null) mType = mPtrMng.newIntCudaPointer();
        if (mTypeCpu == null) mTypeCpu = mPtrMng.newIntCPointer();
        if (mIListSortCpu == null) mIListSortCpu = mPtrMng.newIntCPointer();
        
        final int nlocal = aPair.atomNlocal();
        final int nghost = aPair.atomNghost();
        mNLocal.set(nlocal);
        mNGhost.set(nghost);
        DoubleCPointer tBoxLo = aPair.domainBoxlo();
        DoubleCPointer tBoxHi = aPair.domainBoxhi();
        
        mCopyTimer.from();
        double xlo = tBoxLo.getAt(0), ylo = tBoxLo.getAt(1), zlo = tBoxLo.getAt(2);
        mPtrMng.ensureCapacity(mPosX, 3L*(nlocal+nghost));
        mPtrMng.ensureCapacity(mPosCpu, 3L*(nlocal+nghost));
        mPtrMng.ensureCapacity(mType, (nlocal+nghost));
        mPtrMng.ensureCapacity(mTypeCpu, (nlocal+nghost));
        mPtrMng.ensureCapacity(mIListSortCpu, (nlocal+nghost));
        initPosTypeLmp0(
            nlocal, nghost,
            xlo, ylo, zlo,
            aPair.atomX().ptr_(), mPosX.ptr_(), mPosCpu.ptr_(),
            aPair.atomType().ptr_(), mType.ptr_(), mTypeCpu.ptr_(),
            mSortByType, aPair.atomNtypes(), mIListSortCpu.ptr_()
        );
        mPosY = mPosX.plus(nlocal+nghost);
        mPosZ = mPosY.plus(nlocal+nghost);
        mCopyTimer.to();
        
        double ax = tBoxHi.getAt(0) - xlo;
        double by = tBoxHi.getAt(1) - ylo;
        double cz = tBoxHi.getAt(2) - zlo;
        IntCPointer tPbc = aPair.domainPeriodicity();
        if (aPair.domainTriclinic()) {
            double bx = aPair.domainXy().get();
            double cx = aPair.domainXz().get();
            double cy = aPair.domainYz().get();
            initBox(ax, 0, 0, bx, by, 0, cx, cy, cz, tPbc.getAt(0)==1, tPbc.getAt(1)==1, tPbc.getAt(2)==1);
        } else {
            initBox(ax, by, cz, tPbc.getAt(0)==1, tPbc.getAt(1)==1, tPbc.getAt(2)==1);
        }
        
        mCellTimer.from();
        initCells(nlocal, nghost);
        buildCells(nlocal, nghost);
        validCells(nlocal, nghost);
        mCellTimer.to();
        
        mNlTimer.from();
        initNl(nlocal);
        buildNl(nlocal, nghost);
        validNl(nlocal, nghost);
        mNlTimer.to();
    }
    public void buildGpumd(int number_of_particles, boolean pbcX, boolean pbcY, boolean pbcZ,  IBox box,
                           DoubleCudaPointer g_posx, DoubleCudaPointer g_posy, DoubleCudaPointer g_posz, IntCudaPointer g_type) throws CudaException {
        if (mSortByType) throw new UnsupportedOperationException("build GPUMD NL for sort-by-type");
        // 这里要求输入的 posXYZ 已经经过 PBC wrap，经过测试至少目前版本的 GPUMD 是满足的
        
        if (mPosX == null) mPosX = mPtrMng.newDoubleCudaPointer();
        if (mPosY == null) mPosY = mPtrMng.newDoubleCudaPointer();
        if (mPosZ == null) mPosZ = mPtrMng.newDoubleCudaPointer();
        if (mType == null) mType = mPtrMng.newIntCudaPointer();
        if (mIndex == null) mIndex = mPtrMng.newIntCudaPointer();
        
        @SuppressWarnings("UnnecessaryLocalVariable")
        final int nlocal = number_of_particles;
        mNLocal.set(nlocal);
        if (box.isPrism()) {
            initBox(box.ax(), box.ay(), box.az(), box.bx(), box.by(), box.bz(), box.cx(), box.cy(), box.cz(), pbcX, pbcY, pbcZ);
        } else {
            initBox(box.x(), box.y(), box.z(), pbcX, pbcY, pbcZ);
        }
        
        mGhostTimer.from();
        initGhost(nlocal);
        buildGhost(nlocal, g_posx, g_posy, g_posz, g_type);
        validGhost(nlocal, g_posx, g_posy, g_posz, g_type);
        mGhostTimer.to();
        final int nghost = mNGhost.get();
        
        mCellTimer.from();
        initCells(nlocal, nghost);
        buildCells(nlocal, nghost);
        validCells(nlocal, nghost);
        mCellTimer.to();
        
        mNlTimer.from();
        initNl(nlocal);
        buildNl(nlocal, nghost);
        validNl(nlocal, nghost);
        mNlTimer.to();
    }
    
    private static native int initPosTypeLmp0(
        int nlocal, int nghost, double xlo, double ylo, double zlo,
        long posLmp, long pos, long posCpu,
        long typeLmp, long type, long typeCpu,
        boolean sortByType, int ntypes, long ilistSortCpu);
    
    private static native int initCells0(
        int sliceX, int sliceY, int sliceZ, long cellsTot, long cells, long cellsCpu,
        int localCellCapacity, int ghostCellCapacity);
    
    private static native int buildGhost0(
        int aBlockSize, int aBatchSize, int nlocal, boolean aPrism, double ax, double ay, double az,
        double bx, double by, double bz, double cx, double cy, double cz,
        double abx, double aby, double abz, double bcx, double bcy, double bcz,
        double cax, double cay, double caz, double abNorm, double bcNorm, double caNorm,
        double px, double py, double pz, int repX, int repY, int repZ,
        long posRawX, long posRawY, long posRawZ, long typeRaw, double rcut,
        long posX, long posY, long posZ, long type, long index,
        long inGhost, long nghostPar, long nghostParCpu, int nghostCapacity, long nghost);
    
    private static native int buildCells0(
        int aBlockSize, int nlocal, int nghost, boolean aPrism, double ax, double ay, double az,
        double bx, double by, double bz, double cx, double cy, double cz,
        long posX, long posY, long posZ,
        int sliceX, int sliceY, int sliceZ,
        long cells, long cellSize, long cellSizeCpu,
        int localCellCapacity, int ghostCellCapacity,
        long localCellMax, long ghostCellMax);
    
    private static native int buildNl0(
        int aBlockSize, int nlocal, int nghost, boolean aPrism, double ax, double ay, double az,
        double bx, double by, double bz, double cx, double cy, double cz,
        long posX, long posY, long posZ,
        int sliceX, int sliceY, int sliceZ,
        long cells, long cellSize, double rcutsq,
        long nl, long nlSize, long nlSizeCpu, int nlCapacity, long nlMax);
}
