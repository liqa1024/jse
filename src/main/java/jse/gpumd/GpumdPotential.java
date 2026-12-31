package jse.gpumd;

import jse.atom.Box;
import jse.atom.BoxPrism;
import jse.atom.IBox;
import jse.code.IO;
import jse.code.SP;
import jse.gpu.DoubleCudaPointer;
import jse.gpu.IntCudaPointer;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.jetbrains.annotations.ApiStatus;

import java.io.File;


public abstract class GpumdPotential implements AutoCloseable {
    /**
     * 通过反射来获取类，可以是文件路径，也可以是类路径；
     * 这里简单处理，先尝试当文件路径，然后再尝试当类路径
     * @param aClassNameOrPath 类路径的名称或者是 groovy 的脚本文件路径
     * @param aArgs 初始化 potential 的参数，其和 GPUMD in 文件原始参数保持一致，因此对于
     *              jse potential 其会满足 {@code aArgs[0] == 'path/to/setting.txt'}
     *              以及 {@code aArgs[1] == aClassNameOrPath}
     * @return 需要的对象
     */
    public static GpumdPotential of(String aClassNameOrPath, String... aArgs) throws Exception {
        Class<?> tClazz;
        // 对于旧版 NNAP 进行兼容性直接调用
        String[] tTokens = IO.Text.splitBlank(IO.readAllLines(aArgs[0]).get(0));
        if (tTokens[0].equals("nnap_zbl") || tTokens[0].equals("nnap")) {
            String[] tArgs;
            if (aArgs.length == 2) {
                tArgs = new String[3];
                tArgs[0] = aArgs[0];
                tArgs[1] = "jsex.nnap.GpumdNNAP";
                tArgs[2] = aArgs[1];
            } else {
                tArgs = aArgs;
            }
            return (GpumdPotential) InvokerHelper.invokeConstructorOf(jsex.nnap.GpumdNNAP.class, tArgs);
        }
        // 对于常见势函数文件进行直接排除避免错误调用导致的复杂解析
        if (aClassNameOrPath.endsWith(".json") || aClassNameOrPath.endsWith(".jnn") || aClassNameOrPath.endsWith(".txt") ||
            aClassNameOrPath.endsWith(".yml") || aClassNameOrPath.endsWith(".yaml")) {
            throw new IllegalArgumentException("Invalid groovy class path name: " + aClassNameOrPath);
        }
        try {
            tClazz = SP.Groovy.parseClass(aClassNameOrPath);
        } catch (Exception e) {
            try {
                tClazz = SP.Groovy.getClass(aClassNameOrPath);
            } catch (Exception ex) {
                // 这里简单判断然后抛出合适的错误
                if (aClassNameOrPath.endsWith(".groovy") || aClassNameOrPath.contains("/") || aClassNameOrPath.contains("\\") || aClassNameOrPath.contains(File.separator)) throw e;
                else throw ex;
            }
        }
        return (GpumdPotential) InvokerHelper.invokeConstructorOf(tClazz, aArgs);
    }
    
    /**
     * @param aArgs 初始化 potential 的参数，这个参数和 GPUMD potential
     *              参数保持一致为完整的参数，因此一般来说需要从 {@code aArgs[2]}
     *              来获取后续参数
     */
    protected GpumdPotential(String... aArgs) {}
    
    /**
     * GPUMD potential 需要的势函数最大截断半径，即使现在采用 jse 的近邻列表构建实现
     */
    public abstract double rcutMax();
    
    /**
     * 由于 GPUMD 没有提供官方接口，这里为手动实现的调用 jse 计算接口；子类继承实现进行计算
     * <p>
     * 目前暂不考虑做多 GPU 支持
     *
     * @param number_of_particles 构型的总原子数
     * @param pbcX x 方向是否是周期边界的
     * @param pbcY y 方向是否是周期边界的
     * @param pbcZ z 方向是否是周期边界的
     * @param box 模拟盒
     * @param g_posx GPU 上的 x 坐标数据
     * @param g_posy GPU 上的 y 坐标数据
     * @param g_posz GPU 上的 z 坐标数据
     * @param g_type GPU 上的种类数据，注意 GPUMD 上 type 编号从 0 开始
     * @param g_fx GPU 上的力 x 分量数据
     * @param g_fy GPU 上的力 y 分量数据
     * @param g_fz GPU 上的力 z 分量数据
     * @param g_virial GPU 上的每原子位力数据，顺序为 {@code xx, yy, zz, xy, xz, yz, yx, zx, zy}
     * @param g_potential GPU 上的能量数据
     */
    public abstract void compute(
        int number_of_particles, boolean pbcX, boolean pbcY, boolean pbcZ, IBox box,
        DoubleCudaPointer g_posx, DoubleCudaPointer g_posy, DoubleCudaPointer g_posz, IntCudaPointer g_type,
        DoubleCudaPointer g_fx, DoubleCudaPointer g_fy, DoubleCudaPointer g_fz,
        DoubleCudaPointer g_virial, DoubleCudaPointer g_potential) throws Exception;
    
    @ApiStatus.Internal
    protected final void compute_(
        int number_of_particles, boolean boxPrism, boolean pbcX, boolean pbcY, boolean pbcZ,
        double ax, double ay, double az, double bx, double by, double bz, double cx, double cy, double cz,
        long g_posx, long g_posy, long g_posz, long g_type,
        long g_fx, long g_fy, long g_fz, long g_virial, long g_potential) throws Exception {
        IBox box;
        if (boxPrism) {
            box = new BoxPrism(ax, ay, az, bx, by, bz, cx, cy, cz);
        } else {
            box = new Box(ax, by, cz);
        }
        compute(
            number_of_particles, pbcX, pbcY, pbcZ, box,
            new DoubleCudaPointer(g_posx), new DoubleCudaPointer(g_posy), new DoubleCudaPointer(g_posz),
            new IntCudaPointer(g_type),
            new DoubleCudaPointer(g_fx), new DoubleCudaPointer(g_fy), new DoubleCudaPointer(g_fz),
            new DoubleCudaPointer(g_virial), new DoubleCudaPointer(g_potential)
        );
    }
    
    /**
     * GPUMD potential 析构时调用，用于手动释放一些资源
     */
    @Override public void close() throws Exception {/**/}
}
