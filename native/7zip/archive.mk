# Build only the handlers we route. The single-threaded SDK runs all stream
# callbacks on the JNI caller's thread, including during solid block repacks.
bridge := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
ST_MODE = 1
DISABLE_RAR = 1
override ARC_OBJS = $(C_OBJS) $(COMMON_OBJS) $(WIN_OBJS) $(7ZIP_COMMON_OBJS) \
    $(AR_COMMON_OBJS) $(7Z_OBJS) $(ZIP_OBJS) $(TAR_OBJS) $(COMPRESS_OBJS) $(CRYPTO_OBJS) \
    $(CAB_OBJS) $(CHM_OBJS) $(ISO_OBJS) $(NSIS_OBJS) $(UDF_OBJS) $(WIM_OBJS) \
    $O/Base64Handler.o $O/GzHandler.o $O/Bz2Handler.o $O/XzHandler.o $O/DmgHandler.o \
    $O/HandlerCont.o $O/PeHandler.o
include makefile.gcc
CFLAGS_WARN_WALL = -Wall
FLAGS_BASE = -Os -ffunction-sections -fdata-sections -fvisibility=hidden
CXX_STD_FLAGS = -std=c++17
MY_LIBS = $(O)/archive_jni.o
$(PROGPATH): $(MY_LIBS)
$(O)/archive_jni.o: $(bridge)archive_jni.cpp $(bridge)archive.mk | $(O)
	$(CXX) $(CXXFLAGS) -I../../.. $<
