#include "scan.h"
#include <jni.h>
#include <stdlib.h>

/*
 * dev.earshot.listen.NativeScan.scan: fills `out` with song, score, place and phase of the best songs and returns how
 * many there are, or -1 if something about the input is not right.
 */
extern "C" JNIEXPORT jint JNICALL
Java_dev_earshot_listen_NativeScan_scan(JNIEnv* env, jclass, jobject data, jint codesAt, jint items, jint startsAt, jint songCount, jintArray list,
                                        jbyteArray tables, jint phases, jint length, jint every, jintArray out) {
    constexpr int MOST_PHASES = 16, MOST_BEST = 1024;
    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(data));
    const jlong size = env->GetDirectBufferCapacity(data);
    if (!base || songCount < 0 || items < 0 || codesAt < 0 || startsAt < 0 || codesAt + 4LL * items > size || startsAt + 4LL * (songCount + 1LL) > size) return -1;
    if (phases < 1 || phases > MOST_PHASES || length < 1 || length > songs::MOST_SPAN || every < 1 || (length - 1LL) * every + 1 > songs::MOST_SPAN) return -1;
    const jint tableBytes = phases * length * songs::TABLE;
    const jint chosen = list ? env->GetArrayLength(list) : 0;
    const jint room = env->GetArrayLength(out) / 4;
    if (env->GetArrayLength(tables) < tableBytes || room < 1 || room > MOST_BEST) return -1;

    auto* odds = static_cast<jbyte*>(malloc(tableBytes));
    auto* which = static_cast<jint*>(malloc(sizeof(jint) * (chosen + 1LL)));
    auto* best = static_cast<songs::Best*>(malloc(sizeof(songs::Best) * room));
    auto* padded = static_cast<songs::Padded*>(malloc(sizeof(songs::Padded)));
    jint found = -1;
    if (odds && which && best && padded) {
        env->GetByteArrayRegion(tables, 0, tableBytes, odds);
        if (list) env->GetIntArrayRegion(list, 0, chosen, which);
        songs::Sound sounds[MOST_PHASES];
        for (int p = 0; p < phases; p++) sounds[p] = {odds + p * length * songs::TABLE, length, every};
        songs::Top top{best, room, 0};
        songs::scan(base + codesAt, items, base + startsAt, songCount, list ? which : nullptr, list ? chosen : songCount, sounds, phases, *padded, top);
        static_assert(sizeof(songs::Best) == 4 * sizeof(jint), "copied as it is");
        env->SetIntArrayRegion(out, 0, top.count * 4, reinterpret_cast<const jint*>(best));
        found = top.count;
    }
    free(padded); free(best); free(which); free(odds);
    return found;
}
