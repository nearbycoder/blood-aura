// GLSL programs for the surfaces a Blood XR world is made of. The text comes from the engine's own
// renderer (world_shaders.inc); this picks the variant for a material.
#pragma once

#include <cstdint>
#include <string>

#include "../abi.h"

namespace aura::render {

#include "world_shaders.inc"

/** A program is chosen by a key: the material's shade in the low three bits, then what else is true of it. */
inline constexpr uint32_t kShadeSky = 5;  // No material may use this one.
inline constexpr uint32_t kKeyShade = 7;
inline constexpr uint32_t kKeyTwoSided = 1u << 4;
inline constexpr uint32_t kKeyFog = 1u << 5;
inline constexpr uint32_t kKeyBlend = 1u << 6;
/** Fog thins a surface away instead of tinting it: for added light, and wherever the room shows. */
inline constexpr uint32_t kKeyDissolve = 1u << 7;
inline constexpr uint32_t kKeyTube = 1u << 9;
inline constexpr uint32_t kKeyRound = 1u << 16;
inline constexpr uint32_t kKeyLamp = 1u << 17;
inline constexpr uint32_t kKeySoft = 1u << 25;
inline constexpr uint32_t kKeyCard = 1u << 26;

inline constexpr uint32_t kBlockViews = 0;
inline constexpr uint32_t kBlockEnv = 1;
inline constexpr uint32_t kBlockMaterial = 2;

/** Clears bits that would compile to the same program. */
constexpr uint32_t normalize_key(uint32_t key) {
  const uint32_t shade = key & kKeyShade;
  if (shade == kShadeSky) return shade;
  if (shade != SHADE_LIT) key &= ~(kKeyTwoSided | kKeyLamp);
  if (shade != SHADE_GLOW) key &= ~kKeySoft;
  if (key & (kKeyTube | kKeyRound)) key &= ~kKeyCard;
  if (shade == SHADE_GRID) key = (key & ~kKeyFog) | kKeyBlend;
  if (!(key & kKeyFog)) key &= ~kKeyDissolve;
  return key;
}

/** The lines that make one program different from another. */
inline std::string program_head(uint32_t key) {
  const uint32_t shade = key & kKeyShade;
  std::string head = "#version 300 es\n";
  const auto define = [&head](const char *name, long value) {
    head += "#define ";
    head += name;
    if (value >= 0) head += " " + std::to_string(value);
    head += '\n';
  };
  // GLSL reads an unknown name in #if as an error, so every shade has one, drawn here or not.
  define("WORN", SHADE_WORN), define("TOWN", SHADE_TOWN), define("FINE", SHADE_FINE);
  define("UNLIT", SHADE_UNLIT), define("LIT", SHADE_LIT), define("GLOW", SHADE_GLOW);
  define("FAR", MATF_FAR), define("ROOM", MATF_ROOM);
  define("TEXT", SHADE_TEXT), define("GRID", SHADE_GRID), define("SHADE", shade);
  define("STONE", SHADE_STONE), define("WATER", SHADE_WATER), define("BEAM", SHADE_BEAM);
  define("LIQUID", SHADE_LIQUID), define("THIN", SHADE_THIN), define("INLAY", SHADE_INLAY), define("WET", SHADE_WET);
  define("FLESH", SHADE_FLESH), define("TILE", SHADE_TILE), define("SPLASH", SHADE_SPLASH);
  define("STEEL", SHADE_STEEL), define("BLOOD", SHADE_BLOOD);
  const bool shaped = (shade == SHADE_LIT || shade == SHADE_GLOW) && !(key & kKeySoft);
  if (shaped) define("NEEDS_NORMAL", -1);
  if (shaped || shade == SHADE_GRID || key & kKeyFog) define("NEEDS_VIEW", -1);
  if (key & kKeySoft || shade == SHADE_GRID) define("NEEDS_UV", -1);
  if (key & kKeyTwoSided) define("TWO_SIDED", -1);
  if (key & kKeyTube) define("TUBE", -1);
  if (key & kKeyFog) define("FOG", -1);
  if (key & kKeyBlend) define("BLEND", -1);
  if (key & kKeyDissolve) define("DISSOLVE", -1);
  if (key & kKeyRound) define("ROUND", -1);
  if (key & kKeySoft) define("SOFT", -1);
  if (key & kKeyCard) define("CARD", -1);
  if (key & kKeyLamp) define("LAMPLIT", -1);
  return head;
}

/** `key` must be normalized. */
inline std::string vertex_source(uint32_t key) {
  return program_head(key) + ((key & kKeyShade) == kShadeSky ? SKY_VERTEX : WORLD_VERTEX);
}

inline std::string fragment_source(uint32_t key) {
  return program_head(key) + ((key & kKeyShade) == kShadeSky ? SKY_FRAGMENT : WORLD_FRAGMENT);
}

}  // namespace aura::render
