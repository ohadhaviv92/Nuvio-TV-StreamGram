#include <jni.h>
#include <node.h>
#include <cstdlib>
#include <cstdio>
#include <string>
#include <vector>
extern "C" JNIEXPORT jint JNICALL
Java_com_nuvio_tv_streamgram_StreamGramService_startNode(JNIEnv* env, jobject, jstring script, jstring home) {
    const char* scriptChars = env->GetStringUTFChars(script, nullptr);
    const char* homeChars = env->GetStringUTFChars(home, nullptr);
    std::string scriptPath(scriptChars), dataPath(homeChars);
    env->ReleaseStringUTFChars(script, scriptChars);
    env->ReleaseStringUTFChars(home, homeChars);
    setenv("NUVIO_SG_DATA", dataPath.c_str(), 1);
    // The child may log private account URLs. Never copy its output into logcat.
    freopen("/dev/null", "w", stdout);
    freopen("/dev/null", "w", stderr);
    std::string name("node");
    std::vector<char> arguments;
    arguments.insert(arguments.end(), name.begin(), name.end()); arguments.push_back(0);
    arguments.insert(arguments.end(), scriptPath.begin(), scriptPath.end()); arguments.push_back(0);
    char* argv[] = {arguments.data(), arguments.data() + name.size() + 1};
    return node::Start(2, argv);
}
