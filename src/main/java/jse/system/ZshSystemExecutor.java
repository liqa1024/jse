package jse.system;

import org.jetbrains.annotations.NotNull;

/**
 * 在本地的 zsh 上执行
 * @author liqa
 */
public class ZshSystemExecutor extends LocalSystemExecutor {
    public ZshSystemExecutor() {super();}
    
    private final static String[] ZSH_ARGS = {"zsh", "-c"};
    @Override protected String @NotNull[] programAndArgs_() {return ZSH_ARGS;}
}
