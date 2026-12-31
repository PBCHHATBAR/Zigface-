#include <jni.h>
#include <stddef.h>
#include <stdint.h>

extern size_t zig_id_fields_parse(const char *input, uint8_t back_side, char *output, size_t capacity);

JNIEXPORT jstring JNICALL
Java_com_example_idcard_MainActivity_parseOcrText(
    JNIEnv *env, jobject thiz, jstring text, jboolean back_side
) {
    (void)thiz;
    if (text == NULL) return (*env)->NewStringUTF(env, "{}");
    const char *input = (*env)->GetStringUTFChars(env, text, NULL);
    if (input == NULL) return NULL;
    char output[8192];
    size_t length = zig_id_fields_parse(input, back_side ? 1 : 0, output, sizeof(output) - 1);
    (*env)->ReleaseStringUTFChars(env, text, input);
    if (length >= sizeof(output)) length = sizeof(output) - 1;
    output[length] = '\0';
    return (*env)->NewStringUTF(env, output);
}
