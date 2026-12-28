LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE    := ctnative
LOCAL_SRC_FILES := ct_jni.c
LOCAL_CFLAGS    := -O2 -Wall -Wno-unused-function
LOCAL_LDLIBS    := -llog -ldl
include $(BUILD_SHARED_LIBRARY)
