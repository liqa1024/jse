package jsex.nep;

import jse.code.IO;
import jse.code.OS;
import jse.gpu.CudaCore;
import jse.gpu.CudaJIT;
import jse.gpu.CudaNeighborListGetter;

import static jse.code.Conf.DEBUG;

/**
 * {@link PairNEP} 的 GPU 版本，在 lammps
 * in 文件中添加：
 * <pre> {@code
 * pair_style   jse jsex.nep.PairNEP_gpu
 * pair_coeff   * * path/to/neppot.txt Cu Zr
 * } </pre>
 * 来使用
 */
public class PairNEP_gpu extends PairNEP {
    /** 用于判断是否进行了静态初始化以及方便的手动初始化 */
    public final static class InitHelper {
        private static volatile boolean INITIALIZED = false;
        public static boolean initialized() {return INITIALIZED;}
        @SuppressWarnings({"ResultOfMethodCallIgnored", "UnnecessaryCallToStringValueOf"})
        public static void init() {
            // 手动调用此值来强制初始化
            if (!INITIALIZED) String.valueOf(_INIT_FLAG);
        }
    }
    private final static boolean _INIT_FLAG;
    static {
        PairNEP_gpu.InitHelper.INITIALIZED = true;
        // 需要 cuda jit 和 cuda nl
        CudaJIT.InitHelper.init();
        CudaNeighborListGetter.InitHelper.init();
        _INIT_FLAG = false;
    }
    
    public final static class Conf {
        /**
         * 自定义 NEP LAMMPS GPU 版本会使用的设备编号
         * <p>
         * 也可使用环境变量 {@code JSE_PAIR_NEP_GPU_DEVICE} 来设置
         */
        public static int DEVICE = OS.envI("JSE_PAIR_NEP_GPU_DEVICE", -1);
    }
    
    protected PairNEP_gpu(long aPairPtr) {
        super(aPairPtr);
    }
    @SuppressWarnings("JavaPrintToLogpoint")
    @Override public void settings(String... aArgs) throws Exception {
        super.settings(aArgs);
        int tMe = commMe();
        CudaCore.assignDevice(tMe, Conf.DEVICE);
        if (DEBUG) {
            if (tMe==0) System.out.println("========NEP GPU DEVICE========");
            commBarrier();
            System.out.println("rank: "+tMe+", device: "+ CudaCore.cudaGetDevice());
            commBarrier();
            if (tMe==0) System.out.println("==============================");
        }
    }
    
    @Override public void initStyle() {
        if (!forceNewtonPair()) {
            throw new IllegalArgumentException("Pair style NEP requires newton pair on");
        }
        // gpu 总是手动构造近邻列表
    }
    @Override public void compute() throws Exception {
        mNEP.computeLammpsCuda(this);
    }
    @Override protected void initNEP(String aPath) throws Exception {
        mNEP.init_from_file(aPath, "cuda");
    }
    
    @SuppressWarnings("JavaPrintToLogpoint")
    @Override public void close() throws Exception {
        if (DEBUG && commMe()==0) {
            System.out.println("=========NEP GPU TIME=========");
            System.out.printf("copy    time: %s\n", IO.Text.time(mNEP.cudaCopyTime()));
            System.out.printf("compute time: %s\n", IO.Text.time(mNEP.cudaComputeTime()));
            System.out.printf("nl      time: %s\n", IO.Text.time(mNEP.cudaNlTime()));
            System.out.println("==============================");
        }
        super.close();
    }
}
