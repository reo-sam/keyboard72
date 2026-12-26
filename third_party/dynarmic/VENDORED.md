# Vendored dynarmic

[dynarmic](https://github.com/azahar-emu/dynarmic) at commit
`a46601580d5512d324104f985b5f0209dc980ddc` (Azahar's fork), with its bundled
externals at the commits that dynarmic commit pins:

| External | Commit |
| --- | --- |
| [fmt](https://github.com/fmtlib/fmt) | `7b273fbb541c7c9058800bc613f4291274b2d26e` |
| [mcl](https://github.com/azahar-emu/mcl) | `5fc4beaf331037649b10625736b41365defb4f50` (0.1.14) |
| [oaknut](https://github.com/merryhime/oaknut) | `94c726ce0338b054eb8cb5ea91de8fe6c19f4392` |
| [robin-map](https://github.com/Tessil/robin-map) | `054ec5ad67440fcd65e0497e5a27ef31f53fcc7f` |

Only what Keyboard 72 builds is kept: the A32 frontend and the arm64 backend.
Removed: tests, docs, the A64 frontend (but for headers the arm64 backend
includes) and the x86_64 and RISC-V backends
(and the externals only they use: biscuit, catch, xbyak, zydis, zycore), and
the externals' own tests and docs. Every file kept is unchanged from those
commits, except for the changes listed below. Licenses: `LICENSE.txt`
(0BSD) and each external's `LICENSE`.

## Local changes

- `src/dynarmic/backend/arm64/address_space.{h,cpp}`: compact per-block
  bookkeeping (see that commit's message). It cut the keyboard's memory after
  typing on a test phone from 517 to 330 MB with unchanged typing times.
- The same files, `a32_address_space.{h,cpp}`, `emit_arm64.{h,cpp}` and
  `emit_arm64_memory.cpp`: what was left of it, five hash tables and an interval
  map with a set per block, is now four arrays of offsets into the code cache and
  one open-addressed table. For the 107,000 blocks of a start that is about 8
  instead of 80 MB, and translating takes less time. Relinking flushes the
  instruction cache for the changed instructions only. `InvalidateCacheRanges`
  goes through all blocks; it is hardly ever used here.
- `src/dynarmic/common/memory_pool.cpp`: freed IR instruction slabs (one per
  compiled block, a few hundred KiB each) are kept per thread for reuse. With
  GrapheneOS's hardened allocator every such allocation was a fresh mapping,
  and that alone more than doubled the engine's start-up time.
- `src/dynarmic/backend/arm64/{a32_address_space,address_space,emit_arm64_a32}.cpp`,
  `address_space.h`: a jump whose target is not known when it is compiled looks
  the target up in a table of 8,192 recent ones in emitted code, instead of
  leaving it for the block map each time. Taken from
  [Keyboard 67](https://github.com/Noorquacker/keyboard67) (Noorquacker), as are
  the next two. Counted under emulation, 99.5% fewer trips to the block map while
  typing. The table and the return stack are emptied when the code cache is.
- `a32_address_space.cpp`: the verification pass, a check for dynarmic's own
  developers, is not run on every block.
- `src/dynarmic/interface/A32/a32.h`, `a32_interface.cpp`,
  `address_space.{h,cpp}`: `Jit::Precompile` and `Jit::CompiledLocations`, to
  compile a list of blocks ahead of running them. The instruction cache is
  flushed for the new code only.
