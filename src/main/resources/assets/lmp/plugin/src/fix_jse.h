#ifdef FIX_CLASS
// clang-format off
FixStyle(jse,FixJSE);
// clang-format on
#else

#ifndef LMP_FIX_JSE_H
#define LMP_FIX_JSE_H

#include <jni.h>
#include "lammps/fix.h"

namespace LAMMPS_NS {

class FixJSE : public Fix {
public:
    FixJSE(class LAMMPS *, int, char **);
    ~FixJSE() override;
    int setmask() override;
    void init() override;
    void init_list(int, NeighList *) override;
    void setup(int) override;
    void min_setup(int) override;
    
    void initial_integrate(int) override;
    void post_integrate() override;
    void pre_exchange() override;
    void pre_neighbor() override;
    void post_neighbor() override;
    void pre_force(int) override;
    void pre_reverse(int, int) override;
    void post_force(int) override;
    void final_integrate() override;
    void end_of_step() override;
    void post_run() override;
    void min_pre_exchange() override;
    void min_pre_neighbor() override;
    void min_post_neighbor() override;
    void min_pre_force(int) override;
    void min_pre_reverse(int, int) override;
    void min_post_force(int) override;

    int pack_forward_comm(int, int *, double *, int, int *) override;
    void unpack_forward_comm(int, int, double *) override;
    int pack_reverse_comm(int, int, double *) override;
    void unpack_reverse_comm(int, int *, double *) override;
    
    double compute_scalar() override;
    double compute_vector(int) override;
    double compute_array(int, int) override;

protected:
    JNIEnv *mEnv = NULL;
    jobject mCore = NULL;
    NeighList *mNL = NULL;

public:
    void setForceReneighbor(jboolean);
    void setNextReneighbor(jlong);
    void setBoxChange(jint);
    void setNoChangeBox(jboolean);
    jlong nextReneighbor();
    void setNevery(jint);
    void setEnergyGlobalFlag(jboolean);
    void setEnergyPeratomFlag(jboolean);
    void setVirialGlobalFlag(jboolean);
    void setVirialPeratomFlag(jboolean);
    void setEcoupleFlag(jboolean);
    void setTimeIntegrate(jboolean);
    void setTimeDepend(jboolean);
    void setDynamicGroupAllow(jboolean);
    void setScalarFlag(jboolean);
    void setVectorFlag(jboolean);
    void setArrayFlag(jboolean);
    void setSizeVector(jint);
    void setSizeArrayRows(jint);
    void setSizeArrayCols(jint);
    void setGlobalFreq(jint);
    void setExtscalar(jboolean);
    void setExtvector(jboolean);
    void setExtarray(jboolean);
    void setPeratomFlag(jboolean);
    void setSizePeratomCols(jint);
    void setPeratomFreq(jint);
    void setVectorAtom(jlong);
    void setArrayAtom(jlong);
    void setCommForward(jint);
    void setCommReverse(jint);
    
    jint findVariable(jstring);
    jdouble computeVariable(jint);
    void citemeAdd(jstring);
    void neighborRequestDefault(jdouble);
    void neighborRequestFull(jdouble);
    void neighborRequestOccasional(jdouble);
    void neighborRequestOccasionalFull(jdouble);
    void neighborBuildOne();
    jint neighborAgo();
    jdouble neighborCutneighmin();
    jdouble neighborCutneighmax();
    jdouble neighborCuttype(jint);
    jdouble neighborSkin();
    jint igroup_();
    jint groupbit_();
    jlong atomX();
    jlong atomV();
    jlong atomF();
    jlong atomMask();
    jlong atomTag();
    jlong atomType();
    jlong atomMass();
    jlong atomExtract(jstring);
    jlong atomNatoms();
    jint atomNtypes();
    jint atomNlocal();
    jint atomNghost();
    jint atomNmax();
    jint domainDimension();
    jboolean domainBoxExist();
    void domainInit();
    jlong domainPeriodicity();
    jboolean domainBoxChange();
    jboolean domainTriclinic();
    jlong domainXy();
    jlong domainXz();
    jlong domainYz();
    jdouble domainXprd();
    jdouble domainYprd();
    jdouble domainZprd();
    jlong domainH();
    jlong domainHInv();
    jlong domainBoxlo();
    jlong domainBoxhi();
    jlong domainBoxloLamda();
    jlong domainBoxhiLamda();
    jlong domainSublo();
    jlong domainSubhi();
    jlong domainSubloLamda();
    jlong domainSubhiLamda();
    void domainX2lamda1(jint);
    void domainX2lamda2(jlong, jlong);
    void domainLamda2x1(jint);
    void domainLamda2x2(jlong, jlong);
    void domainSetGlobalBox();
    void domainSetLocalBox();
    jint listGnum();
    jint listInum();
    jlong listIlist();
    jlong listNumneigh();
    jlong listFirstneigh();
    jdouble forceBoltz();
    jdouble forcePairCutforce();
    jdouble dt();
    jlong ntimestep();
    jlong firststep();
    jlong laststep();
    jlong beginstep();
    jlong endstep();
    jint commMe();
    jint commNprocs();
    void commBarrier();
    jlong commWorld();
    jdouble commCutghostuser();
    void commForwardComm();
    void commForwardCommThis();
    void commReverseComm();
    void commReverseCommThis();
    jstring unitStyle();
};

}    // namespace LAMMPS_NS

#endif
#endif
