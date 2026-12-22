// Looks for a stretch of sound in tens of thousands of songs.
//
// A song is stored as one item for every half second. An item is 16 numbers of two bits, kept as four bytes in four
// separate rows, so that 16 places in a song can be looked at with one instruction. The sound that was heard comes as
// tables: for each of its items, how much each possible pair of numbers speaks for the song. The score of a place is the
// sum of what the tables say about the items there. Items before the start or after the end of the song count nothing.
//
// Needs no library at all, so it can also be built for a computer to be measured there.
#pragma once
#include <stdint.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#else
#include <tmmintrin.h>
#endif

namespace songs {

constexpr int ROWS = 4;               // bytes of an item
constexpr int TABLE = 16 * 2 * ROWS;  // each byte holds two pairs of numbers, with 16 combinations each
constexpr int WIDTH = 16;             // places looked at together
constexpr int LONGEST = 4096;         // items of a song that are looked at, over half an hour
constexpr int MOST_SPAN = 512;        // items of a song that the sound may reach over

struct Best { int song, score, at, phase; };

/** One phase of the sound. Its items lie `every` items of the song apart. */
struct Sound { const int8_t* tables; int items, every; };

#if defined(__aarch64__)
typedef int8x16_t Bytes;
inline Bytes load(const void* p) { return vld1q_s8(static_cast<const int8_t*>(p)); }
inline Bytes none() { return vdupq_n_s8(0); }
inline Bytes add(Bytes a, Bytes b) { return vqaddq_s8(a, b); }
inline Bytes both(Bytes a, Bytes b) { return vandq_s8(a, b); }
inline Bytes low(Bytes v) { return vandq_s8(v, vdupq_n_s8(15)); }
inline Bytes high(Bytes v) { return vreinterpretq_s8_u8(vshrq_n_u8(vreinterpretq_u8_s8(v), 4)); }
inline Bytes pick(Bytes table, Bytes at) { return vqtbl1q_s8(table, vreinterpretq_u8_s8(at)); }
struct Sums {
    int16x8_t a = vdupq_n_s16(0), b = vdupq_n_s16(0);
    void add(Bytes v) { a = vaddw_s8(a, vget_low_s8(v)); b = vaddw_high_s8(b, v); }
    int top() const { return vmaxvq_s16(vmaxq_s16(a, b)); }
    void store(int16_t* out) const { vst1q_s16(out, a); vst1q_s16(out + 8, b); }
};
#else
typedef __m128i Bytes;
inline Bytes load(const void* p) { return _mm_loadu_si128(static_cast<const __m128i*>(p)); }
inline Bytes none() { return _mm_setzero_si128(); }
inline Bytes add(Bytes a, Bytes b) { return _mm_adds_epi8(a, b); }
inline Bytes both(Bytes a, Bytes b) { return _mm_and_si128(a, b); }
inline Bytes low(Bytes v) { return _mm_and_si128(v, _mm_set1_epi8(15)); }
inline Bytes high(Bytes v) { return _mm_and_si128(_mm_srli_epi16(v, 4), _mm_set1_epi8(15)); }
inline Bytes pick(Bytes table, Bytes at) { return _mm_shuffle_epi8(table, at); }
struct Sums {
    __m128i a = _mm_setzero_si128(), b = _mm_setzero_si128();
    void add(Bytes v) {
        const __m128i sign = _mm_cmpgt_epi8(_mm_setzero_si128(), v);
        a = _mm_add_epi16(a, _mm_unpacklo_epi8(v, sign));
        b = _mm_add_epi16(b, _mm_unpackhi_epi8(v, sign));
    }
    int top() const {
        __m128i m = _mm_max_epi16(a, b);
        m = _mm_max_epi16(m, _mm_srli_si128(m, 8));
        m = _mm_max_epi16(m, _mm_srli_si128(m, 4));
        m = _mm_max_epi16(m, _mm_srli_si128(m, 2));
        return static_cast<int16_t>(_mm_extract_epi16(m, 0));
    }
    void store(int16_t* out) const { _mm_storeu_si128(reinterpret_cast<__m128i*>(out), a); _mm_storeu_si128(reinterpret_cast<__m128i*>(out + 8), b); }
};
#endif

/** Adds up 16 places at once. `rows` points at the first of them, and the rows of the song are `apart` bytes apart. */
template <bool EDGE>
inline Sums scores(const uint8_t* rows, int apart, const Sound& s) {
    Sums sums;
    const int8_t* t = s.tables;
    for (int i = 0; i < s.items; i++, t += TABLE, rows += s.every) {
        Bytes v = none();
        for (int r = 0; r < ROWS; r++) {
            const Bytes b = load(rows + r * apart);
            v = add(v, pick(load(t + r * 32), low(b)));
            v = add(v, pick(load(t + r * 32 + 16), high(b)));
        }
        if (EDGE) v = both(v, load(rows + ROWS * apart));
        sums.add(v);
    }
    return sums;
}

/** A copy of a song with room around it, and a fifth row that says where there is a song at all. */
class Padded {
public:
    void fill(const uint8_t* song, int length) {
        for (int r = 0; r <= ROWS; r++) {
            uint8_t* to = data + r * APART;
            for (int i = 0; i < ROOM; i++) to[i] = 0;
            if (r < ROWS) for (int i = 0; i < length; i++) to[ROOM + i] = song[r * length + i];
            else for (int i = 0; i < length; i++) to[ROOM + i] = 255;
            for (int i = 0; i < ROOM; i++) to[ROOM + length + i] = 0;
        }
    }
    const uint8_t* at(int place) const { return data + ROOM + place; }
    static constexpr int ROOM = MOST_SPAN + 2 * WIDTH;
    static constexpr int APART = LONGEST + 2 * ROOM;
private:
    uint8_t data[(ROWS + 1) * APART];
};

inline void keep(Best& best, const Sums& sums, int at, int phase) {
    const int top = sums.top();
    if (top <= best.score) return;
    int16_t all[WIDTH];
    sums.store(all);
    int i = 0;
    while (all[i] != top) i++;
    best.score = top; best.at = at + i; best.phase = phase;
}

/** The best place in one song, for all phases of the sound. */
inline Best bestPlace(const uint8_t* song, int length, const Sound* sounds, int phases, Padded& padded) {
    Best best{0, INT32_MIN, 0, 0};
    const int span = (sounds[0].items - 1) * sounds[0].every + 1;
    const int spare = length - span; // the last place at which all of the sound is in the song
    padded.fill(song, length);
    if (spare >= WIDTH - 1) {
        for (int p = 0; p < phases; p++) {
            keep(best, scores<true>(padded.at(-WIDTH), Padded::APART, sounds[p]), -WIDTH, p);
            for (int at = 0; at <= spare; at += WIDTH) {
                const int from = at + WIDTH - 1 <= spare ? at : spare - WIDTH + 1; // the last step may overlap the one before
                keep(best, scores<false>(song + from, length, sounds[p]), from, p);
            }
            keep(best, scores<true>(padded.at(spare + 1), Padded::APART, sounds[p]), spare + 1, p);
        }
    } else {
        const int first = (spare < 0 ? spare : 0) - WIDTH, last = (spare > 0 ? spare : 0) + WIDTH;
        for (int p = 0; p < phases; p++)
            for (int at = first; at <= last; at += WIDTH) keep(best, scores<true>(padded.at(at), Padded::APART, sounds[p]), at, p);
    }
    return best;
}

/** The best songs so far, best first. Among equals the earlier one stays ahead. */
struct Top {
    Best* list; int room, count;
    void offer(const Best& b) {
        if (count == room && b.score <= list[count - 1].score) return;
        int i = count < room ? count++ : count - 1;
        for (; i > 0 && list[i - 1].score < b.score; i--) list[i] = list[i - 1];
        list[i] = b;
    }
};

inline uint32_t number(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16 | static_cast<uint32_t>(p[3]) << 24; }

/**
 * Looks at the songs in `list`, or at all of them without one. `starts` says at which item each song begins, with one
 * more number for the end of the last. A song that lies outside of the `items` there are is left out, so a damaged file
 * can at worst give wrong names.
 */
inline void scan(const uint8_t* codes, int64_t items, const uint8_t* starts, int songs, const int32_t* list, int count, const Sound* sounds, int phases, Padded& padded, Top& top) {
    for (int n = 0; n < count; n++) {
        const int s = list ? list[n] : n;
        if (s < 0 || s >= songs) continue;
        const int64_t from = number(starts + 4 * static_cast<int64_t>(s)), until = number(starts + 4 * static_cast<int64_t>(s) + 4);
        if (from >= until || until > items || until - from > LONGEST) continue;
        Best b = bestPlace(codes + from * ROWS, static_cast<int>(until - from), sounds, phases, padded);
        b.song = s;
        top.offer(b);
    }
}

} // namespace songs
