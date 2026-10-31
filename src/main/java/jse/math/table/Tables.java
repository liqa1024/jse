package jse.math.table;

import groovy.lang.Closure;
import groovy.transform.stc.ClosureParams;
import groovy.transform.stc.FromString;
import jep.JepException;
import jep.python.PyCallable;
import jse.code.IO;
import jse.code.UT;
import jse.math.matrix.IMatrix;
import jse.math.matrix.IMatrixGetter;
import jse.math.vector.IVector;

import java.util.Collection;

import static jse.code.CS.ZL_STR;

/**
 * 方便创建列表的工具类，默认获取 {@link Table}
 * @author liqa
 */
public class Tables {
    private Tables() {}
    
    public static Table zeros(int aNumRows) {return Table.zeros(aNumRows);}
    public static Table zeros(int aNumRows, String... aHeads) {return Table.zeros(aNumRows, aHeads);}
    public static Table zeros(int aNumRows, int aNumCols) {return Table.zeros(aNumRows, aNumCols);}
    
    public static Table from(int aNumRows, String[] aHeads, IMatrixGetter aDataGetter) {
        Table rTable = zeros(aNumRows, aHeads);
        rTable.asMatrix().fill(aDataGetter);
        return rTable;
    }
    public static Table from(int aNumRows, Collection<? extends CharSequence> aHeads, IMatrixGetter aDataGetter) {
        return from(aNumRows, IO.Text.toArray(aHeads), aDataGetter);
    }
    public static Table from(int aNumRows, int aNumCols, IMatrixGetter aDataGetter) {
        Table rTable = zeros(aNumRows, aNumCols);
        rTable.asMatrix().fill(aDataGetter);
        return rTable;
    }
    public static Table from(IMatrix aData, String... aHeads) {
        if (aHeads==null || aHeads.length==0) return from(aData);
        Table rTable = zeros(aData.nrows(), aHeads);
        rTable.asMatrix().fill(aData);
        return rTable;
    }
    public static Table from(IMatrix aData) {
        Table rTable = zeros(aData.nrows(), aData.ncols());
        rTable.asMatrix().fill(aData);
        return rTable;
    }
    public static Table from(ITable aTable) {
        if (aTable instanceof Table) return ((Table)aTable).copy();
        Table rTable = zeros(aTable.nrows(), aTable.heads().toArray(ZL_STR));
        rTable.asMatrix().fill(aTable.asMatrix());
        return rTable;
    }
    /// Groovy stuff
    public static Table from(int aNumRows, String[] aHeads, @ClosureParams(value=FromString.class, options={"int,int"}) final Closure<? extends Number> aGroovyTask) {
        return from(aNumRows, aHeads, (i, j) -> UT.Code.doubleValue(aGroovyTask.call(i, j)));
    }
    public static Table from(int aNumRows, Collection<? extends CharSequence> aHeads, @ClosureParams(value=FromString.class, options={"int,int"}) final Closure<? extends Number> aGroovyTask) {
        return from(aNumRows, aHeads, (i, j) -> UT.Code.doubleValue(aGroovyTask.call(i, j)));
    }
    public static Table from(int aNumRows, int aNumCols, @ClosureParams(value=FromString.class, options={"int,int"}) final Closure<? extends Number> aGroovyTask) {
        return from(aNumRows, aNumCols, (i, j) -> UT.Code.doubleValue(aGroovyTask.call(i, j)));
    }
    
    /// python stuff
    public static Table from_compat(int aNumRows, String[] aHeads, IMatrixGetter aDataGetter) {return from(aNumRows, aHeads, aDataGetter);}
    public static Table from_compat(int aNumRows, Collection<? extends CharSequence> aHeads, IMatrixGetter aDataGetter) {return from(aNumRows, aHeads, aDataGetter);}
    public static Table from_compat(int aNumRows, int aNumCols, IMatrixGetter aDataGetter) {return from(aNumRows, aNumCols, aDataGetter);}
    public static Table from_compat(IMatrix aData, String... aHeads) {return from(aData, aHeads);}
    public static Table from_compat(IMatrix aData) {return from(aData);}
    public static Table from_compat(ITable aTable) {return from(aTable);}
    public static Table from_compat(Collection<?> aRows, String... aHeads) {return from(aRows, aHeads);}
    public static Table from_compat(Collection<?> aRows) {return from(aRows);}
    public static Table from_compat(int aNumRows, String[] aHeads, PyCallable aPyCallable) throws JepException {
        return from(aNumRows, aHeads, (i, j) -> UT.Code.doubleValue(aPyCallable.callAs(Number.class, i, j)));
    }
    public static Table from_compat(int aNumRows, Collection<? extends CharSequence> aHeads, PyCallable aPyCallable) throws JepException {
        return from(aNumRows, aHeads, (i, j) -> UT.Code.doubleValue(aPyCallable.callAs(Number.class, i, j)));
    }
    public static Table from_compat(int aNumRows, int aNumCols, PyCallable aPyCallable) throws JepException {
        return from(aNumRows, aNumCols, (i, j) -> UT.Code.doubleValue(aPyCallable.callAs(Number.class, i, j)));
    }
    
    public static Table from(Collection<?> aRows, String... aHeads) {return fromRows(aRows, aHeads);}
    public static Table from(Collection<?> aRows) {return fromRows(aRows);}
    public static Table fromRows(Collection<?> aRows, String... aHeads) {
        if (aHeads==null || aHeads.length==0) return fromRows(aRows);
        Table rTable = zeros(aRows.size(), aHeads);
        rTable.asMatrix().fillWithRows(aRows);
        return rTable;
    }
    public static Table fromRows(Collection<?> aRows) {
        int tNumCols;
        Object tFirst = UT.Code.first(aRows);
        if (tFirst instanceof Collection) {
            tNumCols = ((Collection<?>)tFirst).size();
        } else
        if (tFirst instanceof IVector) {
            tNumCols = ((IVector)tFirst).size();
        } else
        if (tFirst instanceof double[]) {
            tNumCols = ((double[])tFirst).length;
        } else {
            throw new IllegalArgumentException("Type of Row Must be Collection<? extends Number>, IVector or double[]");
        }
        Table rTable = zeros(aRows.size(), tNumCols);
        rTable.asMatrix().fillWithRows(aRows);
        return rTable;
    }
    public static Table fromCols(Collection<?> aCols, String... aHeads) {
        if (aHeads==null || aHeads.length==0) return fromCols(aCols);
        int tNumRows;
        Object tFirst = UT.Code.first(aCols);
        if (tFirst instanceof Collection) {
            tNumRows = ((Collection<?>)tFirst).size();
        } else
        if (tFirst instanceof IVector) {
            tNumRows = ((IVector)tFirst).size();
        } else
        if (tFirst instanceof double[]) {
            tNumRows = ((double[])tFirst).length;
        } else {
            throw new IllegalArgumentException("Type of Column Must be Collection<? extends Number>, IVector or double[]");
        }
        Table rTable = zeros(tNumRows, aHeads);
        rTable.asMatrix().fillWithCols(aCols);
        return rTable;
    }
    public static Table fromCols(Collection<?> aCols) {
        int tNumRows;
        Object tFirst = UT.Code.first(aCols);
        if (tFirst instanceof Collection) {
            tNumRows = ((Collection<?>)tFirst).size();
        } else
        if (tFirst instanceof IVector) {
            tNumRows = ((IVector)tFirst).size();
        } else
        if (tFirst instanceof double[]) {
            tNumRows = ((double[])tFirst).length;
        } else {
            throw new IllegalArgumentException("Type of Column Must be Collection<? extends Number>, IVector or double[]");
        }
        Table rTable = zeros(tNumRows, aCols.size());
        rTable.asMatrix().fillWithCols(aCols);
        return rTable;
    }
}
