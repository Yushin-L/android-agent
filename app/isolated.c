/* Single-use, isolated Android service only. Never initialize Python in the app VM. */
#include <jni.h>
#include <stdlib.h>
#include <stdio.h>
extern int Py_BytesMain(int, char **);

JNIEXPORT jint JNICALL
Java_dev_androidagent_probe_IsolatedShell_start(JNIEnv *env, jclass cls, jstring apk,
                                               jstring libs, jstring data, jint fd) {
    const char *zip = (*env)->GetStringUTFChars(env, apk, 0);
    const char *lib = (*env)->GetStringUTFChars(env, libs, 0);
    const char *private_dir = (*env)->GetStringUTFChars(env, data, 0);
    char path[4096], number[32];
    if (!zip || !lib || !private_dir || snprintf(path, sizeof(path), "%s/isolated", zip) >= (int)sizeof(path))
        return 126;
    snprintf(number, sizeof(number), "%d", fd);
    if (setenv("PYTHONPATH", path, 1) || setenv("PYTHONHOME", "/nonexistent", 1) ||
        setenv("PYTHONUTF8", "1", 1)) return 126;
    char *args[] = {"isolated", "-B", "-S", "-P", "-c",
                    "import bootstrap; bootstrap.start()", (char *)lib, number, (char *)private_dir, NULL};
    return Py_BytesMain(9, args);
}
