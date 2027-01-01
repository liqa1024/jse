package jsex.nnap;

import jse.atom.IBox;
import jse.code.IO;
import jse.gpu.CudaException;
import jse.gpu.DoubleCudaPointer;
import jse.gpu.IntCudaPointer;
import jse.gpumd.GpumdPotential;
import jse.jit.SimpleJIT;

import java.util.Objects;

import static jse.code.Conf.DEBUG;

/**
 * {@link GpumdPotential} 的 NNAP 版本，在 GPUMD
 * in 文件中添加：
 * <pre> {@code
 * potential    jse.txt jsex.nnap.GpumdNNAP path/to/nnpot.json
 * } </pre>
 * 来使用；其中 {@code jse.txt} 为 GPUMD 需要的势函数设置文件，形式为：
 * <pre> {@code
 * <potential_type> <ntypes> <symobols...>
 * } </pre>
 * 例如这里可以是：
 * <pre> {@code
 * jse 2 Cu Zr
 * } </pre>
 * 注意种类数和元素符号顺序需要和势函数文件中完全一致（会自动检测），可以通过 shell 命令：
 * <pre> {@code
 * jse -t "println(new jsex.nnap.NNAP('path/to/nnpot.json')).symbols().join(' ')"
 * } </pre>
 * 来简单查看
 */
public class GpumdNNAP extends GpumdPotential {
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
        InitHelper.INITIALIZED = true;
        // 现在只需要 jit 初始化即可
        SimpleJIT.InitHelper.init();
        _INIT_FLAG = false;
    }
    
    final NNAP mNNAP;
    protected GpumdNNAP(String... aArgs) throws Exception {
        super(aArgs);
        if (aArgs==null || aArgs.length!=3) {
            throw new IllegalArgumentException("Invalid arguments for jse potential, must be like `jse.txt jsex.nnap.GpumdNNAP path/to/nnpot.json`");
        }
        String[] tTokens = IO.Text.splitBlank(IO.readAllLines(aArgs[0]).get(0));
        if (tTokens[0].equals("nnap_zbl")) {
            throw new UnsupportedOperationException("nnap_zbl is not supported now");
        }
        if (!tTokens[0].equals("nnap") && !tTokens[0].equals("jse")) {
            throw new IllegalArgumentException("Invalid potential type `"+tTokens[0]+"`");
        }
        mNNAP = new NNAP(aArgs[2], "cuda");
        
        int tNumTypesToken = Integer.parseInt(tTokens[1]);
        if (tNumTypesToken != tTokens.length-2) {
            throw new IllegalArgumentException("Invalid ntypes, file: "+tNumTypesToken+", real: "+(tTokens.length-2));
        }
        if (tNumTypesToken != mNNAP.ntypes()) {
            String tRealValue = String.join(" ", Objects.requireNonNull(mNNAP.symbols()));
            throw new IllegalArgumentException("Invalid ntypes, file: "+tNumTypesToken+", nnap: "+mNNAP.ntypes()+"\n    Real value: "+mNNAP.ntypes()+" "+tRealValue);
        }
        for (int type = 1; type <= tNumTypesToken; ++type) {
            if (!tTokens[type+1].equals(mNNAP.symbol(type))) {
                String tRealValue = String.join(" ", Objects.requireNonNull(mNNAP.symbols()));
                throw new IllegalArgumentException("Invalid symbol, file: "+tTokens[type+1]+", nnap: "+mNNAP.symbol(type)+"\n    Real value: "+tRealValue);
            }
        }
    }
    
    @Override public double rcutMax() {
        return mNNAP.rcutMax();
    }
    @Override
    public void compute(int number_of_particles, boolean pbcX, boolean pbcY, boolean pbcZ, IBox box,
                        DoubleCudaPointer g_posx, DoubleCudaPointer g_posy, DoubleCudaPointer g_posz, IntCudaPointer g_type,
                        DoubleCudaPointer g_fx, DoubleCudaPointer g_fy, DoubleCudaPointer g_fz,
                        DoubleCudaPointer g_virial, DoubleCudaPointer g_potential) throws CudaException {
        mNNAP.computeGpumd(
            number_of_particles, pbcX, pbcY, pbcZ, box,
            g_posx, g_posy, g_posz, g_type,
            g_fx, g_fy, g_fz, g_virial, g_potential
        );
    }
    
    @SuppressWarnings("JavaPrintToLogpoint")
    @Override public void close() throws Exception {
        if (DEBUG) {
            System.out.println("=========NNAP GPU TIME=========");
            System.out.printf("compute time: %s\n", IO.Text.time(mNNAP.cudaComputeTime()));
            System.out.printf("nl      time: %s\n", IO.Text.time(mNNAP.cudaNlTime()));
            System.out.println("===============================");
        }
        mNNAP.close();
    }
}
