# Aura Tabletop

A 90 Hz floating holographic 8×8 spatial **Chess & Checkers** board for XREAL Aura, written in
Blood 0.0.26 on Blood XR (`bxr.abi` v1). The board floats additively at tabletop height
(`y = 0.95 m`, `z = -1.1 m`) with a glowing border rim, alternating translucent obsidian and
cyan-etched squares, three reticles and a pre-allocated pool of 32 distinct holographic pieces.

## Modes and pieces

- **Chess (mode 0)** — 16 **Cyan/Silver** pieces on ranks 1–2 and 16 **Crimson/Gold** pieces on
  ranks 7–8, with distinct sculpted silhouettes and heights for Pawn, Rook, Knight, Bishop, Queen
  and King (~5.7 cm to ~9.0 cm). Legal moves include standard movement, pawn double
  steps, captures, promotion to Queen, check, checkmate and stalemate detection (castling and
  en passant are not included).
- **Checkers (mode 1)** — 24 **discs** (12 each side) on the dark squares of ranks 1–3 and 6–8.
  Men move diagonally forward; captures jump an adjacent enemy into an empty square behind it;
  reaching the far rank crowns a king that can move and capture in all diagonal directions.
- Both modes start with the **Cyan/Silver** side to move.

## Bare-hand, controller and desktop play

- **Bare-hand pinch**: pinch (index/thumb) over a friendly piece to pick it up. The piece lifts
  smoothly above the board, rotates gently and follows `pinch_point`.
- While lifted, the board highlights the **nearest legal target square** (gold for a capture,
  cyan-white for a quiet move). Opening the fingers snaps the piece magnetically into that square
  when the hand is within `0.068 m` of the target centre; elsewhere it returns safely to its
  origin square. Controllers use the same trigger/squeeze path.
- Captured pieces lift off the board into the **floating capture trays** beside the board (Cyan's
  captures on the right, Crimson's on the left), dimmed and scaled down. Turns toggle after every
  legal move.
- On a desktop or touch page, point the cursor at the board plane and click/drag the same way.
- The headset menu (`f.menu_open`) pauses the game clock and interaction while tracking and
  drawing continue.

## Board geometry

Square indexing is standard: `sq = rank * 8 + file`, `a1 = 0`, `b1 = 1`, …, `h8 = 63`.
Square centres are at:

```text
x = (file - 3.5) * 0.08
z = -1.1 + (3.5 - rank) * 0.08
```

The board plane is `y = 0.95`, spanning `x ∈ [-0.32, 0.32]` and `z ∈ [-1.42, -0.78]`.
Registered square centres are dark piece squares; light squares carry the cyan etched frame.

## Rendering

- Additive unlit tiles, cyan etch frames, border rim and reticles; additive glow-shaded pieces;
  all additive surfaces use `MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE`.
- `MODE_AR` writes a pure black environment so black is passthrough on XREAL Aura's additive
  optics. VR and flat previews add a midnight sky, grid floor, two far glows and drifting motes.
- All 147 entities (64 tiles, 32 etch frames, rim, two tray bases, two tray rims, three reticles,
  32 piece entities, grid, two glows, eight motes) are spawned hidden once in `setup`.
  Warm frames perform no heap allocations and never grow WASM memory.
- 12 meshes: unit tile, cell etch frame, board rim frame, ring, soft halo, and seven piece
  silhouettes (Pawn, Rook, Knight, Bishop, Queen, King, Checkers disc). 5 materials: tile, line,
  piece glow, grid and halo.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the tabletop. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target **90 Hz**, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, steps and draws one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the 12 meshes. |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the 5 materials. |
| `bxr_free(h)` | Releases the state box. |
| `tabletop_state(h, out)` | Writes 24 state words and returns the count written. |
| `tabletop_move(h, from_sq, to_sq)` | Applies a legal move (`from_sq`, `to_sq` in `0..63`); returns `1` on success, `0` if illegal / game over. |
| `tabletop_set_mode(h, mode)` | Selects `0 = Chess` or `1 = Checkers` and resets the board for that mode. Invalid modes are ignored. |
| `tabletop_reset(h)` | Resets the current mode to its opening position. |

### `tabletop_state` words

No-square / no-piece sentinels are `64`. Booleans are `0` or `1`.

| Index | Word | Meaning |
|---|---|---|
| 0 | `mode` | `0 = Chess`, `1 = Checkers`. |
| 1 | `turn` | `0 = Cyan/Silver` (moves toward higher ranks), `1 = Crimson/Gold`. |
| 2 | `lifted` | `1` while a piece is held and lifted above the board. |
| 3 | `held_from` | Origin square of the lifted piece, or `64`. |
| 4 | `hover_sq` | Square under the open hand / pointer / lifted piece, or `64`. |
| 5 | `target_sq` | Nearest legal target square while holding, or `64`. |
| 6 | `selected_sq` | Selected origin square while holding, or `64`. |
| 7 | `pieces_cyan` | Cyan/Silver pieces still on the board. |
| 8 | `pieces_crimson` | Crimson/Gold pieces still on the board. |
| 9 | `captured_cyan` | Cyan/Silver pieces captured (in Crimson's tray). |
| 10 | `captured_crimson` | Crimson/Gold pieces captured (in Cyan's tray). |
| 11 | `moves` | Legal moves completed since reset. |
| 12 | `check` | `1` if the side to move is in check (Chess). |
| 13 | `checkmate` | `1` if the side to move is checkmated (Chess). |
| 14 | `game_over` | `1` on checkmate, stalemate or a side with no legal moves. |
| 15 | `time_ms` | Game clock in milliseconds; frozen while paused. |
| 16 | `target_hz` | `90`. |
| 17 | `frames` | Frames stepped on this handle (not reset by `tabletop_reset`). |
| 18 | `active_pieces` | `pieces_cyan + pieces_crimson`. |
| 19 | `tray_count` | `captured_cyan + captured_crimson`. |
| 20 | `last_from` | Previous move origin square, or `64`. |
| 21 | `last_to` | Previous move destination square, or `64`. |
| 22 | `last_capture` | Captured piece kind (`0` none, `1` pawn … `6` king, `7` disc). |
| 23 | `status` | `0` idle, `1` lifted, `2` moved, `3` captured, `4` cancelled/illegal, `5` promoted/game-over, `6` checkmate. |

## Build and test

```sh
node tools/build-tabletop.mjs                    # -> dist/aura-tabletop.wasm + site/xr/aura-tabletop.wasm
node --test tests/aura-tabletop.test.mjs         # Node integration tests
(cd xr-engine/tabletop && ~/.blood/bin/blood test .)   # Blood unit tests, including zero-alloc check
```

`xr-engine/tabletop` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the
root `workspace.blood` stays untouched. `tools/build-tabletop.mjs` refreshes the `engine/` copies
of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
