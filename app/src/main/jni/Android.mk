LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := lenscast_rotation
LOCAL_SRC_FILES := rotation.c smoothing.c
LOCAL_CFLAGS := -O3 -Wall -Wextra -Werror
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
