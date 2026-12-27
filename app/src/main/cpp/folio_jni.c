/* Thin JNI wrapper over folio_core. See engine/PdfNative.kt. */
#include <android/bitmap.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "folio_core.h"

#define EXPORT(type, name) \
    JNIEXPORT type JNICALL Java_com_tbtechs_folioreader_engine_PdfNative_##name

static folio_doc *as_doc(jlong handle) { return (folio_doc *)(intptr_t)handle; }

static jobjectArray new_objects(JNIEnv *env, jsize length) {
    jclass object = (*env)->FindClass(env, "java/lang/Object");
    if (!object) return NULL;
    jobjectArray array = (*env)->NewObjectArray(env, length, object, NULL);
    (*env)->DeleteLocalRef(env, object);
    return array;
}

/* Addresses come from untrusted files, so hand them over as bytes, not as JNI strings. */
static void set_bytes(JNIEnv *env, jobjectArray array, jsize index, const char *text) {
    if (!text) return;
    jsize length = (jsize)strlen(text);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (!bytes) return;
    (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte *)text);
    (*env)->SetObjectArrayElement(env, array, index, bytes);
    (*env)->DeleteLocalRef(env, bytes);
}

EXPORT(void, init)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    static const char *font_paths[] = {"/system/fonts", NULL};
    folio_init(font_paths);
}

EXPORT(jlong, open)(JNIEnv *env, jobject self, jint fd, jbyteArray password, jintArray error) {
    (void)self;
    char *secret = NULL;
    if (password) {
        jsize length = (*env)->GetArrayLength(env, password);
        secret = calloc(1, (size_t)length + 1);
        if (secret) (*env)->GetByteArrayRegion(env, password, 0, length, (jbyte *)secret);
    }
    jint code = FOLIO_OK;
    int result = FOLIO_OK;
    /* The caller keeps its descriptor; the document owns a duplicate. */
    folio_doc *doc = folio_open(dup(fd), secret, &result);
    free(secret);
    code = result;
    (*env)->SetIntArrayRegion(env, error, 0, 1, &code);
    return (jlong)(intptr_t)doc;
}

EXPORT(jlong, newDocument)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return (jlong)(intptr_t)folio_new_document();
}

EXPORT(void, close)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    folio_close(as_doc(handle));
}

EXPORT(void, cancel)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    folio_cancel(as_doc(handle));
}

EXPORT(jfloatArray, pageSizes)(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    int count = folio_page_count(as_doc(handle));
    float *sizes = malloc(sizeof(float) * 2 * (size_t)(count > 0 ? count : 1));
    if (!sizes) return NULL;
    for (int i = 0; i < count; i++) {
        folio_page_size(as_doc(handle), i, &sizes[i * 2], &sizes[i * 2 + 1]);
    }
    jfloatArray result = (*env)->NewFloatArray(env, count * 2);
    if (result) (*env)->SetFloatArrayRegion(env, result, 0, count * 2, sizes);
    free(sizes);
    return result;
}

EXPORT(jint, render)(JNIEnv *env, jobject self, jlong handle, jint page, jobject bitmap,
                     jint start_x, jint start_y, jint size_x, jint size_y, jboolean annotations) {
    (void)self;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return FOLIO_ERR_UNKNOWN;
    }
    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return FOLIO_ERR_MEMORY;
    }
    int result = folio_render(as_doc(handle), page, pixels, (int)info.width, (int)info.height,
                              (int)info.stride, start_x, start_y, size_x, size_y, annotations);
    AndroidBitmap_unlockPixels(env, bitmap);
    return result;
}

/* Returns {String text, float[] boxes}. */
EXPORT(jobjectArray, text)(JNIEnv *env, jobject self, jlong handle, jint page) {
    (void)self;
    folio_text text;
    if (folio_load_text(as_doc(handle), page, &text) != FOLIO_OK) return NULL;
    jobjectArray result = NULL;
    jstring chars = (*env)->NewString(env, (const jchar *)text.chars, text.length);
    jfloatArray boxes = chars ? (*env)->NewFloatArray(env, text.length * 4) : NULL;
    if (boxes) {
        (*env)->SetFloatArrayRegion(env, boxes, 0, text.length * 4, text.boxes);
        result = new_objects(env, 2);
        if (result) {
            (*env)->SetObjectArrayElement(env, result, 0, chars);
            (*env)->SetObjectArrayElement(env, result, 1, boxes);
        }
    }
    folio_free_text(&text);
    return result;
}

/* Returns {float[] rects, int[] pages, float[] offsets, Object[] addresses}. */
EXPORT(jobjectArray, links)(JNIEnv *env, jobject self, jlong handle, jint page) {
    (void)self;
    folio_link *links = NULL;
    int count = 0;
    if (folio_load_links(as_doc(handle), page, &links, &count) != FOLIO_OK) return NULL;
    jfloatArray rects = (*env)->NewFloatArray(env, count * 4);
    jintArray pages = rects ? (*env)->NewIntArray(env, count) : NULL;
    jfloatArray offsets = pages ? (*env)->NewFloatArray(env, count) : NULL;
    jobjectArray addresses = offsets ? new_objects(env, count) : NULL;
    jobjectArray result = addresses ? new_objects(env, 4) : NULL;
    if (result) {
        for (int i = 0; i < count; i++) {
            float rect[4] = {links[i].left, links[i].top, links[i].right, links[i].bottom};
            jint target = links[i].dest_page;
            (*env)->SetFloatArrayRegion(env, rects, i * 4, 4, rect);
            (*env)->SetIntArrayRegion(env, pages, i, 1, &target);
            (*env)->SetFloatArrayRegion(env, offsets, i, 1, &links[i].dest_y);
            set_bytes(env, addresses, i, links[i].uri);
        }
        (*env)->SetObjectArrayElement(env, result, 0, rects);
        (*env)->SetObjectArrayElement(env, result, 1, pages);
        (*env)->SetObjectArrayElement(env, result, 2, offsets);
        (*env)->SetObjectArrayElement(env, result, 3, addresses);
    }
    folio_free_links(links, count);
    return result;
}

/* Returns {Object[] titles, int[] levels, int[] pages, float[] offsets, Object[] addresses}. */
EXPORT(jobjectArray, outline)(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    folio_outline_item *items = NULL;
    int count = 0;
    if (folio_load_outline(as_doc(handle), &items, &count) != FOLIO_OK) return NULL;
    jobjectArray titles = new_objects(env, count);
    jintArray levels = titles ? (*env)->NewIntArray(env, count) : NULL;
    jintArray pages = levels ? (*env)->NewIntArray(env, count) : NULL;
    jfloatArray offsets = pages ? (*env)->NewFloatArray(env, count) : NULL;
    jobjectArray addresses = offsets ? new_objects(env, count) : NULL;
    jobjectArray result = addresses ? new_objects(env, 5) : NULL;
    if (result) {
        static const jchar empty[1] = {0};
        for (int i = 0; i < count; i++) {
            const jchar *title = items[i].title ? (const jchar *)items[i].title : empty;
            jstring name = (*env)->NewString(env, title, items[i].title ? items[i].title_length : 0);
            if (!name) break;
            (*env)->SetObjectArrayElement(env, titles, i, name);
            (*env)->DeleteLocalRef(env, name);
            jint level = items[i].level;
            jint target = items[i].dest_page;
            (*env)->SetIntArrayRegion(env, levels, i, 1, &level);
            (*env)->SetIntArrayRegion(env, pages, i, 1, &target);
            (*env)->SetFloatArrayRegion(env, offsets, i, 1, &items[i].dest_y);
            set_bytes(env, addresses, i, items[i].uri);
        }
        (*env)->SetObjectArrayElement(env, result, 0, titles);
        (*env)->SetObjectArrayElement(env, result, 1, levels);
        (*env)->SetObjectArrayElement(env, result, 2, pages);
        (*env)->SetObjectArrayElement(env, result, 3, offsets);
        (*env)->SetObjectArrayElement(env, result, 4, addresses);
    }
    folio_free_outline(items, count);
    return result;
}

EXPORT(jstring, meta)(JNIEnv *env, jobject self, jlong handle, jstring tag) {
    (void)self;
    const char *name = (*env)->GetStringUTFChars(env, tag, NULL);
    if (!name) return NULL;
    uint16_t buffer[1024];
    int length = folio_meta(as_doc(handle), name, buffer, 1024);
    (*env)->ReleaseStringUTFChars(env, tag, name);
    return (*env)->NewString(env, (const jchar *)buffer, length);
}

EXPORT(jlong, permissions)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    return (jlong)folio_permissions(as_doc(handle));
}

EXPORT(jint, securityRevision)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    return folio_security_revision(as_doc(handle));
}

EXPORT(jint, formType)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    return folio_form_type(as_doc(handle));
}

EXPORT(jint, merge)(JNIEnv *env, jobject self, jlongArray handles, jint out_fd) {
    (void)self;
    jsize count = (*env)->GetArrayLength(env, handles);
    jlong *values = (*env)->GetLongArrayElements(env, handles, NULL);
    if (!values) return FOLIO_ERR_MEMORY;
    folio_doc **docs = malloc(sizeof(*docs) * (size_t)(count > 0 ? count : 1));
    int result = FOLIO_ERR_MEMORY;
    if (docs) {
        for (jsize i = 0; i < count; i++) docs[i] = as_doc(values[i]);
        result = folio_merge(docs, count, out_fd);
        free(docs);
    }
    (*env)->ReleaseLongArrayElements(env, handles, values, JNI_ABORT);
    return result;
}

EXPORT(jint, append)(JNIEnv *env, jobject self, jlong handle, jlong more, jint out_fd) {
    (void)env; (void)self;
    return folio_append(as_doc(handle), as_doc(more), out_fd);
}

EXPORT(jint, organize)(JNIEnv *env, jobject self, jlong handle, jintArray order, jintArray turns,
                       jboolean force_new, jint out_fd) {
    (void)self;
    jsize count = (*env)->GetArrayLength(env, order);
    if ((*env)->GetArrayLength(env, turns) != count) return FOLIO_ERR_UNKNOWN;
    jint *pages = (*env)->GetIntArrayElements(env, order, NULL);
    jint *rotations = (*env)->GetIntArrayElements(env, turns, NULL);
    int result = FOLIO_ERR_MEMORY;
    if (pages && rotations) {
        result = folio_organize(as_doc(handle), (const int *)pages, (const int *)rotations, count,
                                force_new, out_fd);
    }
    if (pages) (*env)->ReleaseIntArrayElements(env, order, pages, JNI_ABORT);
    if (rotations) (*env)->ReleaseIntArrayElements(env, turns, rotations, JNI_ABORT);
    return result;
}

EXPORT(jint, addJpegPage)(JNIEnv *env, jobject self, jlong handle, jint jpeg_fd, jfloat width,
                          jfloat height, jdoubleArray matrix) {
    (void)self;
    if ((*env)->GetArrayLength(env, matrix) != 6) return FOLIO_ERR_UNKNOWN;
    double values[6];
    (*env)->GetDoubleArrayRegion(env, matrix, 0, 6, values);
    return folio_add_jpeg_page(as_doc(handle), jpeg_fd, width, height, values);
}

EXPORT(jint, save)(JNIEnv *env, jobject self, jlong handle, jint out_fd) {
    (void)env; (void)self;
    return folio_save(as_doc(handle), out_fd);
}

EXPORT(jint, savePlain)(JNIEnv *env, jobject self, jlong handle, jint out_fd) {
    (void)env; (void)self;
    return folio_save_plain(as_doc(handle), out_fd);
}
