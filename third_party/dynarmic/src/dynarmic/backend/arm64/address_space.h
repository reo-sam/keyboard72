/* This file is part of the dynarmic project.
 * Copyright (c) 2022 MerryMage
 * SPDX-License-Identifier: 0BSD
 */

#pragma once

#include <optional>
#include <vector>

#include <mcl/stdint.hpp>
#include <oaknut/code_block.hpp>
#include <oaknut/oaknut.hpp>
#include <tsl/robin_set.h>

#include "dynarmic/backend/arm64/emit_arm64.h"
#include "dynarmic/backend/arm64/fastmem.h"
#include "dynarmic/interface/halt_reason.h"
#include "dynarmic/ir/basic_block.h"
#include "dynarmic/ir/location_descriptor.h"

namespace Dynarmic::Backend::Arm64 {

class AddressSpace {
public:
    explicit AddressSpace(size_t code_cache_size);
    virtual ~AddressSpace();

    virtual IR::Block GenerateIR(IR::LocationDescriptor) const = 0;

    CodePtr Get(IR::LocationDescriptor descriptor);

    // Returns "most likely" LocationDescriptor assocated with the emitted code at that location
    std::optional<IR::LocationDescriptor> ReverseGetLocation(CodePtr host_pc);

    // Returns "most likely" entry_point associated with the emitted code at that location
    CodePtr ReverseGetEntryPoint(CodePtr host_pc);

    CodePtr GetOrEmit(IR::LocationDescriptor descriptor);

    // Emitted blocks in the order they were emitted.
    template<typename F>
    void ForEachEmitted(F f) const {
        for (const auto& block : blocks) {
            f(block.location);
        }
    }

    void InvalidateBasicBlocks(const tsl::robin_set<IR::LocationDescriptor>& descriptors);

    void ClearCache();

    void DumpDisassembly() const;

protected:
    // Direct-mapped cache in front of block_entries, probed by the emitted dispatcher.
    struct FastDispatchEntry {
        u64 location_descriptor;
        CodePtr code_ptr;
    };
    static_assert(sizeof(FastDispatchEntry) == 16);
    static constexpr size_t fast_dispatch_table_bits = 13;
    static constexpr FastDispatchEntry fast_dispatch_empty{~u64(0), nullptr};

    // Has to match the lookup in A32AddressSpace::EmitPrelude.
    static constexpr size_t FastDispatchIndex(u64 location_descriptor) {
        const u32 pc = static_cast<u32>(location_descriptor);
        return ((pc ^ (pc >> fast_dispatch_table_bits)) >> 1) & ((size_t(1) << fast_dispatch_table_bits) - 1);
    }

    virtual EmitConfig GetEmitConfig() = 0;
    virtual void RegisterNewBasicBlock(const IR::Block& block, const EmittedBlockInfo& block_info) = 0;

    void ProtectCodeMemory() {
#if defined(DYNARMIC_ENABLE_NO_EXECUTE_SUPPORT) || defined(__APPLE__) || defined(__OpenBSD__)
        mem.protect();
#endif
    }

    void UnprotectCodeMemory() {
#if defined(DYNARMIC_ENABLE_NO_EXECUTE_SUPPORT) || defined(__APPLE__) || defined(__OpenBSD__)
        mem.unprotect();
#endif
    }

    size_t GetRemainingSize();
    EmittedBlockInfo Emit(IR::Block ir_block);
    void Link(EmittedBlockInfo& block);
    void LinkBlockLink(CodePtr site, CodePtr target_ptr, BlockRelocationType type);
    void RelinkForDescriptor(IR::LocationDescriptor target_descriptor, CodePtr target_ptr);

    FakeCall FastmemCallback(u64 host_pc);

    const size_t code_cache_size;
    oaknut::CodeBlock mem;
    oaknut::CodeGenerator code;

    // Everything below is kept for every emitted block, a hundred thousand of them for
    // a large guest, so it is plain arrays of offsets into the code cache.
    static constexpr u32 none = ~u32(0);

    u32 CodeOffset(CodePtr ptr) const { return static_cast<u32>(ptr - reinterpret_cast<CodePtr>(mem.ptr())); }
    CodePtr CodeAt(u32 offset) const { return reinterpret_cast<CodePtr>(mem.ptr()) + offset; }

    // Sorted by code: it is only appended until ClearCache empties everything. Older,
    // invalidated blocks stay in it.
    struct EmittedBlock {
        IR::LocationDescriptor location;
        u32 code_offset;
        u32 guest_end;  // low half of the address behind the block's guest code
    };
    std::vector<EmittedBlock> blocks;
    const EmittedBlock* FindBlock(CodePtr host_pc) const;

    // A place in emitted code that jumps to or loads the address of a block.
    struct BlockLinkSite {
        u32 next;  // site with the same target, or none
        u32 code_offset : 31;
        u32 type : 1;
    };
    static_assert(sizeof(BlockLinkSite) == 8);
    std::vector<BlockLinkSite> block_links;

    // For each location its current code, if any, and what links to it, whether or not
    // there is code: an open-addressed table that grows by a quarter.
    struct Target {
        u64 location = ~u64(0);
        u32 code_offset = none;
        u32 first_link = none;
    };
    static_assert(sizeof(Target) == 16);
    class TargetTable {
    public:
        Target* Find(IR::LocationDescriptor location);
        // The reference holds until the next call.
        Target& FindOrAdd(IR::LocationDescriptor location);
        void Clear();

    private:
        size_t Slot(u64 location) const;
        void Grow();

        std::vector<Target> slots;
        size_t used = 0;
    };
    TargetTable targets;

    // Fastmem patch sites, sorted by code.
    struct FastmemSite {
        u32 code_offset;
        u32 fallback_offset;
        u32 inst_name : 31;
        u32 recompile : 1;
    };
    static_assert(sizeof(FastmemSite) == 12);
    std::vector<FastmemSite> fastmem_sites;

    // Empty unless the frontend's dispatcher uses it.
    std::vector<FastDispatchEntry> fast_dispatch_table;
    // Bumped whenever previously returned CodePtrs become dangling.
    size_t cache_generation = 0;

    ExceptionHandler exception_handler;
    FastmemManager fastmem_manager;

    struct PreludeInfo {
        std::ptrdiff_t end_of_prelude;

        using RunCodeFuncType = HaltReason (*)(CodePtr entry_point, void* jit_state, volatile u32* halt_reason);
        RunCodeFuncType run_code;
        RunCodeFuncType step_code;
        void* return_to_dispatcher;
        void* return_from_run_code;

        void* read_memory_8;
        void* read_memory_16;
        void* read_memory_32;
        void* read_memory_64;
        void* read_memory_128;
        void* wrapped_read_memory_8;
        void* wrapped_read_memory_16;
        void* wrapped_read_memory_32;
        void* wrapped_read_memory_64;
        void* wrapped_read_memory_128;
        void* exclusive_read_memory_8;
        void* exclusive_read_memory_16;
        void* exclusive_read_memory_32;
        void* exclusive_read_memory_64;
        void* exclusive_read_memory_128;
        void* write_memory_8;
        void* write_memory_16;
        void* write_memory_32;
        void* write_memory_64;
        void* write_memory_128;
        void* wrapped_write_memory_8;
        void* wrapped_write_memory_16;
        void* wrapped_write_memory_32;
        void* wrapped_write_memory_64;
        void* wrapped_write_memory_128;
        void* exclusive_write_memory_8;
        void* exclusive_write_memory_16;
        void* exclusive_write_memory_32;
        void* exclusive_write_memory_64;
        void* exclusive_write_memory_128;

        void* call_svc;
        void* exception_raised;
        void* dc_raised;
        void* ic_raised;
        void* isb_raised;

        void* get_cntpct;
        void* add_ticks;
        void* get_ticks_remaining;
    } prelude_info;
};

}  // namespace Dynarmic::Backend::Arm64
