#include "pair_jse.h"

#include "LmpPlugin.h"
#include "LmpPair.h"

#include "lammps/atom.h"
#include "lammps/comm.h"
#include "lammps/domain.h"
#include "lammps/citeme.h"
#include "lammps/error.h"
#include "lammps/force.h"
#include "lammps/input.h"
#include "lammps/memory.h"
#include "lammps/update.h"
#include "lammps/neigh_list.h"
#include "lammps/neighbor.h"
#include "lammps/variable.h"

#include <cstdint>

using namespace LAMMPS_NS;

/* ---------------------------------------------------------------------- */

PairJSE::PairJSE(LAMMPS *aLmp) : Pair(aLmp) {
    single_enable = 0;
    restartinfo = 0;
    manybody_flag = 1;
}

PairJSE::~PairJSE() {
    if (allocated) {
        memory->destroy(setflag);
        memory->destroy(cutsq);
    }
    if (mCore != NULL && mEnv != NULL) {
        JSE_LMPPAIR::close(mEnv, mCore);
        // only check, no error on destructor
        JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me);
        
        mEnv->DeleteGlobalRef(mCore);
        mCore = NULL;
        JSE_LMPPAIR::uncacheJClass(mEnv);
    }
}

/* ---------------------------------------------------------------------- */

void PairJSE::compute(int eflag, int vflag) {
    ev_init(eflag, vflag);
    JSE_LMPPAIR::compute(mEnv, mCore);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to compute");
}

double PairJSE::single(int i, int j, int itype, int jtype, double rsq, double factor_coul, double factor_lj, double &fforce) {
    double out = JSE_LMPPAIR::single(mEnv, mCore, i, j, itype, jtype, rsq, factor_coul, factor_lj, fforce);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to call single");
    return out;
}

void PairJSE::allocate() {
    allocated = 1;
    int n = atom->ntypes + 1;
    
    memory->create(setflag, n, n, "pair:setflag");
    for (int i = 1; i < n; ++i) for (int j = i; j < n; ++j) setflag[i][j] = 1;
    
    memory->create(cutsq, n, n, "pair:cutsq");
}

/** global settings, init LmpPair here */
void PairJSE::settings(int aArgc, char **aArgv) {
    if (aArgc < 1) error->all(FLERR, "Illegal pair_style jse command");
    
    // init jni env
    if (mEnv == NULL) {
        jboolean tSuc = JSE_LMPPLUGIN::initJVM(&mEnv);
        if (!tSuc) error->all(FLERR, "Fail to init jvm");
        if (mEnv == NULL) error->all(FLERR, "Fail to get jni env");
    }
    // init java LmpPair object
    jboolean tSuc = JSE_LMPPAIR::cacheJClass(mEnv);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me) || !tSuc) error->all(FLERR, "Fail to cache class of java LmpPair");
    jobject tObj = JSE_LMPPAIR::newJObject(mEnv, aArgv[0], this);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me) || tObj==NULL) error->all(FLERR, "Fail to create java LmpPair object");
    if (mCore != NULL) mEnv->DeleteGlobalRef(mCore);
    mCore = mEnv->NewGlobalRef(tObj);
    mEnv->DeleteLocalRef(tObj);
    // call settings in LmpPair
    JSE_LMPPAIR::settings(mEnv, mCore, aArgc, aArgv);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to call settings");
}

/* ---------------------------------------------------------------------- */

void PairJSE::coeff(int aArgc, char **aArgv) {
    if (!allocated) allocate();
    JSE_LMPPAIR::coeff(mEnv, mCore, aArgc, aArgv);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to set coeff");
}

void PairJSE::init_style() {
    JSE_LMPPAIR::initStyle(mEnv, mCore);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to init_style");
}

double PairJSE::init_one(int i, int j) {
    double cutij = JSE_LMPPAIR::initOne(mEnv, mCore, i, j);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me) || cutij<=0.0) error->all(FLERR, "Fail to init_one");
    return cutij;
}

int PairJSE::pack_forward_comm(int n, int *list, double *buf, int pbc_flag, int *pbc) {
    int out = JSE_LMPPAIR::packForwardComm(mEnv, mCore, n, list, buf, pbc_flag, pbc);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to pack_forward_comm");
    return out;
}
void PairJSE::unpack_forward_comm(int n, int first, double *buf) {
    JSE_LMPPAIR::unpackForwardComm(mEnv, mCore, n, first, buf);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to unpack_forward_comm");
}
int PairJSE::pack_reverse_comm(int n, int first, double *buf) {
    int out = JSE_LMPPAIR::packReverseComm(mEnv, mCore, n, first, buf);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to pack_reverse_comm");
    return out;
}
void PairJSE::unpack_reverse_comm(int n, int *list, double *buf) {
    JSE_LMPPAIR::unpackReverseComm(mEnv, mCore, n, list, buf);
    if (JSE_LMPPLUGIN::exceptionCheck(mEnv, comm->me)) error->all(FLERR, "Fail to unpack_reverse_comm");
}

/* ---------------------------------------------------------------------- */
jint PairJSE::findVariable(jstring name) {
    const char *name_c = mEnv->GetStringUTFChars(name, NULL);
    if (name_c==NULL) return -1; // OOM
    int ivar = input->variable->find(name_c);
    mEnv->ReleaseStringUTFChars(name, name_c);
    return (jint)ivar;
}
jdouble PairJSE::computeVariable(jint ivar) {
    return input->variable->compute_equal(ivar);
}
void PairJSE::citemeAdd(jstring cite) {
    if (lmp->citeme == NULL) return;
    const char *cite_c = mEnv->GetStringUTFChars(cite, NULL);
    if (cite_c==NULL) return; // OOM
    lmp->citeme->add(cite_c);
    mEnv->ReleaseStringUTFChars(cite, cite_c);
}

void PairJSE::setSingleEnable(jboolean flag) {
    single_enable = flag ? 1 : 0;
}
void PairJSE::setOneCoeff(jboolean flag) {
    one_coeff = flag ? 1 : 0;
}
void PairJSE::setManybodyFlag(jboolean flag) {
    manybody_flag = flag ? 1 : 0;
}
void PairJSE::setUnitConvertFlag(jint flag) {
    unit_convert_flag = (int)flag;
}
void PairJSE::setNoVirialFdotrCompute(jboolean flag) {
    no_virial_fdotr_compute = flag ? 1 : 0;
}
void PairJSE::setFinitecutflag(jboolean flag) {
    finitecutflag = flag ? 1 : 0;
}
void PairJSE::setGhostneigh(jboolean flag) {
    ghostneigh = flag ? 1 : 0;
}
void PairJSE::setCentroidstressflag(jint flag) {
    centroidstressflag = (int)flag;
}
void PairJSE::setCommForward(jint size) {
    comm_forward = (int)size;
}
void PairJSE::setCommReverse(jint size) {
    comm_reverse = (int)size;
}
void PairJSE::setCommReverseOff(jint size) {
    comm_reverse_off = (int)size;
}

void PairJSE::neighborRequestDefault() {
    neighbor->add_request(this, NeighConst::REQ_DEFAULT);
}
void PairJSE::neighborRequestFull() {
    neighbor->add_request(this, NeighConst::REQ_FULL);
}
jint PairJSE::neighborAgo() {
    return (jint) neighbor->ago;
}
jlong PairJSE::atomX() {
    return (jlong)(intptr_t) atom->x;
}
jlong PairJSE::atomV() {
    return (jlong)(intptr_t) atom->v;
}
jlong PairJSE::atomF() {
    return (jlong)(intptr_t) atom->f;
}
jlong PairJSE::atomTag() {
    return (jlong)(intptr_t) atom->tag;
}
jlong PairJSE::atomType() {
    return (jlong)(intptr_t) atom->type;
}
jlong PairJSE::atomMass() {
    return (jlong)(intptr_t) atom->mass;
}
jlong PairJSE::atomExtract(jstring name) {
    const char *name_c = mEnv->GetStringUTFChars(name, NULL);
    if (name_c==NULL) return 0; // OOM
    jlong ptr = (jlong)(intptr_t) atom->extract(name_c);
    mEnv->ReleaseStringUTFChars(name, name_c);
    return ptr;
}
jlong PairJSE::atomNatoms() {
    return (jlong) atom->natoms;
}
jint PairJSE::atomNtypes() {
    return (jint) atom->ntypes;
}
jint PairJSE::atomNlocal() {
    return (jint) atom->nlocal;
}
jint PairJSE::atomNghost() {
    return (jint) atom->nghost;
}
jint PairJSE::atomNmax() {
    return (jint) atom->nmax;
}
jint PairJSE::domainDimension() {
    return domain->dimension;
}
jboolean PairJSE::domainBoxExist() {
    return domain->box_exist ? JNI_TRUE : JNI_FALSE;
}
void PairJSE::domainInit() {
    domain->init();
}
jlong PairJSE::domainPeriodicity() {
    return (jlong)(intptr_t) domain->periodicity;
}
jboolean PairJSE::domainBoxChange() {
    return domain->box_change ? JNI_TRUE : JNI_FALSE;
}
jlong PairJSE::domainBoxlo() {
    return (jlong)(intptr_t) domain->boxlo;
}
jlong PairJSE::domainBoxhi() {
    return (jlong)(intptr_t) domain->boxhi;
}
jboolean PairJSE::domainTriclinic() {
    return (domain->triclinic) ? JNI_TRUE : JNI_FALSE;
}
jlong PairJSE::domainXy() {
    return (jlong)(intptr_t) &(domain->xy);
}
jlong PairJSE::domainXz() {
    return (jlong)(intptr_t) &(domain->xz);
}
jlong PairJSE::domainYz() {
    return (jlong)(intptr_t) &(domain->yz);
}
jlong PairJSE::forceSpecialLj() {
    return (jlong)(intptr_t) force->special_lj;
}
jboolean PairJSE::forceNewtonPair() {
    return force->newton_pair ? JNI_TRUE : JNI_FALSE;
}
jint PairJSE::listGnum() {
    return (jint) list->gnum;
}
jint PairJSE::listInum() {
    return (jint) list->inum;
}
jlong PairJSE::listIlist() {
    return (jlong)(intptr_t) list->ilist;
}
jlong PairJSE::listNumneigh() {
    return (jlong)(intptr_t) list->numneigh;
}
jlong PairJSE::listFirstneigh() {
    return (jlong)(intptr_t) list->firstneigh;
}
jdouble PairJSE::cutsq_(jint i, jint j) {
    return (jdouble) cutsq[i][j];
}
jlong PairJSE::engVdwl() {
    return (jlong)(intptr_t) &eng_vdwl;
}
jlong PairJSE::engCoul() {
    return (jlong)(intptr_t) &eng_coul;
}
jlong PairJSE::eatom_() {
    return (jlong)(intptr_t) eatom;
}
jlong PairJSE::virial_() {
    return (jlong)(intptr_t) virial;
}
jlong PairJSE::vatom_() {
    return (jlong)(intptr_t) vatom;
}
jlong PairJSE::cvatom_() {
    return (jlong)(intptr_t) cvatom;
}
void PairJSE::evTally(jint i, jint j, jint nlocal, jboolean newtonPair, jdouble evdwl, jdouble ecoul, jdouble fpair, jdouble delx, jdouble dely, jdouble delz) {
    ev_tally((int)i, (int)j, (int)nlocal, (int)newtonPair, (double)evdwl, (double)ecoul, (double)fpair, (double)delx, (double)dely, (double)delz);
}
void PairJSE::evTallyFull(jint i, jdouble evdwl, jdouble ecoul, jdouble fpair, jdouble delx, jdouble dely, jdouble delz) {
    ev_tally_full((int)i, (double)evdwl, (double)ecoul, (double)fpair, (double)delx, (double)dely, (double)delz);
}
void PairJSE::evTallyXYZ(jint i, jint j, jint nlocal, jboolean newtonPair, jdouble evdwl, jdouble ecoul, jdouble fx, jdouble fy, jdouble fz, jdouble delx, jdouble dely, jdouble delz) {
    ev_tally_xyz((int)i, (int)j, (int)nlocal, (int)newtonPair, (double)evdwl, (double)ecoul, (double)fx, (double)fy, (double)fz, (double)delx, (double)dely, (double)delz);
}
void PairJSE::evTallyXYZFull(jint i, jdouble evdwl, jdouble ecoul, jdouble fx, jdouble fy, jdouble fz, jdouble delx, jdouble dely, jdouble delz) {
    ev_tally_xyz_full((int)i, (double)evdwl, (double)ecoul, (double)fx, (double)fy, (double)fz, (double)delx, (double)dely, (double)delz);
}
jboolean PairJSE::evflag_() {
    return evflag ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::vflagEither() {
    return vflag_either ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::vflagGlobal() {
    return vflag_global ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::vflagAtom() {
    return vflag_atom ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::cvflagAtom() {
    return cvflag_atom ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::eflagEither() {
    return eflag_either ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::eflagGlobal() {
    return eflag_global ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::eflagAtom() {
    return eflag_atom ? JNI_TRUE : JNI_FALSE;
}
jboolean PairJSE::vflagFdotr() {
    return vflag_fdotr ? JNI_TRUE : JNI_FALSE;
}
void PairJSE::virialFdotrCompute() {
    virial_fdotr_compute();
}
jint PairJSE::commMe() {
    return (jint) comm->me;
}
jint PairJSE::commNprocs() {
    return (jint) comm->nprocs;
}
void PairJSE::commBarrier() {
    int tExitCode = MPI_Barrier(world);
    JSE_LMPPLUGIN::exceptionCheckMPI(mEnv, tExitCode);
}
jlong PairJSE::commWorld() {
    return (jlong)(intptr_t)world;
}
void PairJSE::commForwardComm() {
    comm->forward_comm();
}
void PairJSE::commForwardCommThis() {
    comm->forward_comm(this);
}
void PairJSE::commReverseComm() {
    comm->reverse_comm();
}
void PairJSE::commReverseCommThis() {
    comm->reverse_comm(this);
}
jstring PairJSE::unitStyle() {
    char *tUnits = lmp->update->unit_style;
    return tUnits!=NULL ? mEnv->NewStringUTF(tUnits) : NULL;
}
