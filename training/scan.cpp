// The app's search as a library for this computer, so that the referee is trained on exactly what it gets on the phone:
//
//     c++ -O3 -march=native -shared -fPIC -I ../app/src/main/cpp scan.cpp -o scan.so      (scan.dll on Windows)
#include "scan.h"

#if defined(_WIN32)
#define PUBLIC extern "C" __declspec(dllexport)
#else
#define PUBLIC extern "C"
#endif

PUBLIC int find(const uint8_t* codes, int64_t items, const uint8_t* starts, int songCount, const int32_t* list, int count, const int8_t* tables, int phases, int length, int every, int32_t* out, int room, void* padded) {
    songs::Sound sounds[64];
    for (int p = 0; p < phases; p++) sounds[p] = {tables + static_cast<int64_t>(p) * length * songs::TABLE, length, every};
    songs::Top top{reinterpret_cast<songs::Best*>(out), room, 0};
    songs::scan(codes, items, starts, songCount, list, count, sounds, phases, *static_cast<songs::Padded*>(padded), top);
    return top.count;
}

PUBLIC int padding() { return sizeof(songs::Padded); }
