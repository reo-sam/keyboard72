/* This file is part of the dynarmic project.
 * Copyright (c) 2022 MerryMage
 * SPDX-License-Identifier: 0BSD
 */

#include <algorithm>
#include <cstdio>

#include <mcl/bit_cast.hpp>

#include "dynarmic/backend/arm64/a64_address_space.h"
#include "dynarmic/backend/arm64/a64_jitstate.h"
#include "dynarmic/backend/arm64/abi.h"
#include "dynarmic/backend/arm64/devirtualize.h"
#include "dynarmic/backend/arm64/emit_arm64.h"
#include "dynarmic/backend/arm64/stack_layout.h"
#include "dynarmic/common/cast_util.h"
#include "dynarmic/common/fp/fpcr.h"
#include "dynarmic/common/llvm_disassemble.h"
#include "dynarmic/interface/exclusive_monitor.h"

namespace Dynarmic::Backend::Arm64 {

AddressSpace::AddressSpace(size_t code_cache_size)
        : code_cache_size(code_cache_size)
        , mem(code_cache_size)
        , code(mem.ptr(), mem.ptr())
        , fastmem_manager(exception_handler) {
    ASSERT_MSG(code_cache_size <= 128 * 1024 * 1024, "code_cache_size > 128 MiB not currently supported");

    exception_handler.Register(mem, code_cache_size);
    exception_handler.SetFastmemCallback([this](u64 host_pc) {
        return FastmemCallback(host_pc);
    });
}

AddressSpace::~AddressSpace() = default;

size_t AddressSpace::TargetTable::Slot(u64 location) const {
    const u64 hash = (location ^ (location >> 32)) * 0x9e3779b97f4a7c15;
    return static_cast<size_t>(((hash >> 32) * slots.size()) >> 32);
}

AddressSpace::Target* AddressSpace::TargetTable::Find(IR::LocationDescriptor location) {
    if (slots.empty()) {
        return nullptr;
    }
    for (size_t i = Slot(location.Value());; i = i + 1 == slots.size() ? 0 : i + 1) {
        if (slots[i].location == location.Value()) {
            return &slots[i];
        }
        if (slots[i].location == Target{}.location) {
            return nullptr;
        }
    }
}

AddressSpace::Target& AddressSpace::TargetTable::FindOrAdd(IR::LocationDescriptor location) {
    if (Target* const found = Find(location)) {
        return *found;
    }
    if (used + 1 > slots.size() / 5 * 4) {
        Grow();
    }
    used++;
    size_t i = Slot(location.Value());
    while (slots[i].location != Target{}.location) {
        i = i + 1 == slots.size() ? 0 : i + 1;
    }
    slots[i].location = location.Value();
    return slots[i];
}

void AddressSpace::TargetTable::Grow() {
    std::vector<Target> old(std::max<size_t>(1024, slots.size() + slots.size() / 4));
    old.swap(slots);
    for (const Target& target : old) {
        if (target.location == Target{}.location) {
            continue;
        }
        size_t i = Slot(target.location);
        while (slots[i].location != Target{}.location) {
            i = i + 1 == slots.size() ? 0 : i + 1;
        }
        slots[i] = target;
    }
}

void AddressSpace::TargetTable::Clear() {
    slots = {};
    used = 0;
}

CodePtr AddressSpace::Get(IR::LocationDescriptor descriptor) {
    const Target* const target = targets.Find(descriptor);
    return target && target->code_offset != none ? CodeAt(target->code_offset) : nullptr;
}

const AddressSpace::EmittedBlock* AddressSpace::FindBlock(CodePtr host_pc) const {
    const auto iter = std::upper_bound(blocks.begin(), blocks.end(), host_pc,
                                       [this](CodePtr pc, const EmittedBlock& block) { return pc < CodeAt(block.code_offset); });
    // upper_bound locates the first block behind host_pc, so we need to decrement
    return iter == blocks.begin() ? nullptr : &*(iter - 1);
}

std::optional<IR::LocationDescriptor> AddressSpace::ReverseGetLocation(CodePtr host_pc) {
    if (const EmittedBlock* const block = FindBlock(host_pc)) {
        return block->location;
    }
    return std::nullopt;
}

CodePtr AddressSpace::ReverseGetEntryPoint(CodePtr host_pc) {
    const EmittedBlock* const block = FindBlock(host_pc);
    return block ? CodeAt(block->code_offset) : nullptr;
}

CodePtr AddressSpace::GetOrEmit(IR::LocationDescriptor descriptor) {
    if (CodePtr block_entry = Get(descriptor)) {
        return block_entry;
    }

    IR::Block ir_block = GenerateIR(descriptor);
    const EmittedBlockInfo block_info = Emit(std::move(ir_block));
    return block_info.entry_point;
}

void AddressSpace::InvalidateBasicBlocks(const tsl::robin_set<IR::LocationDescriptor>& descriptors) {
    UnprotectCodeMemory();

    for (const auto& descriptor : descriptors) {
        if (!Get(descriptor)) {
            continue;
        }

        // Unlink before removal because InvalidateBasicBlocks can be called within a fastmem callback,
        // and the currently executing block may have references to itself which need to be unlinked.
        RelinkForDescriptor(descriptor, nullptr);

        targets.Find(descriptor)->code_offset = none;

        if (!fast_dispatch_table.empty()) {
            auto& entry = fast_dispatch_table[FastDispatchIndex(descriptor.Value())];
            if (entry.location_descriptor == descriptor.Value()) {
                entry = fast_dispatch_empty;
            }
        }
    }

    ProtectCodeMemory();
}

void AddressSpace::ClearCache() {
    blocks.clear();
    block_links.clear();
    targets.Clear();
    fastmem_sites.clear();
    std::fill(fast_dispatch_table.begin(), fast_dispatch_table.end(), fast_dispatch_empty);
    cache_generation++;
    code.set_offset(prelude_info.end_of_prelude);
}

void AddressSpace::DumpDisassembly() const {
    for (u32* ptr = mem.ptr(); ptr < code.xptr<u32*>(); ptr++) {
        std::printf("%s", Common::DisassembleAArch64(*ptr, mcl::bit_cast<u64>(ptr)).c_str());
    }
}

size_t AddressSpace::GetRemainingSize() {
    return code_cache_size - static_cast<size_t>(code.offset());
}

EmittedBlockInfo AddressSpace::Emit(IR::Block block) {
    if (GetRemainingSize() < 1024 * 1024) {
        ClearCache();
    }

    UnprotectCodeMemory();

    EmittedBlockInfo block_info = EmitArm64(code, std::move(block), GetEmitConfig(), fastmem_manager);

    const u32 code_offset = CodeOffset(block_info.entry_point);
    ASSERT(!Get(block.Location()));
    targets.FindOrAdd(block.Location()).code_offset = code_offset;
    ASSERT(blocks.empty() || blocks.back().code_offset < code_offset);
    blocks.push_back({block.Location(), code_offset, static_cast<u32>(block.EndLocation().Value())});

    for (const auto& [ptr_offset, patch] : block_info.fastmem_patch_info) {
        const u32 site = code_offset + static_cast<u32>(ptr_offset);
        ASSERT(fastmem_sites.empty() || fastmem_sites.back().code_offset < site);
        fastmem_sites.push_back({site, CodeOffset(mcl::bit_cast<CodePtr>(patch.fc.call_pc)), std::get<1>(patch.marker), patch.recompile});
    }

    Link(block_info);
    RelinkForDescriptor(block.Location(), block_info.entry_point);

    mem.invalidate(reinterpret_cast<u32*>(block_info.entry_point), block_info.size);
    ProtectCodeMemory();

    RegisterNewBasicBlock(block, block_info);

    return block_info;
}

void AddressSpace::Link(EmittedBlockInfo& block_info) {
    using namespace oaknut;
    using namespace oaknut::util;

    for (auto [ptr_offset, target] : block_info.relocations) {
        CodeGenerator c{mem.ptr(), mem.ptr()};
        c.set_xptr(reinterpret_cast<u32*>(block_info.entry_point + ptr_offset));

        switch (target) {
        case LinkTarget::ReturnToDispatcher:
            c.B(prelude_info.return_to_dispatcher);
            break;
        case LinkTarget::ReturnFromRunCode:
            c.B(prelude_info.return_from_run_code);
            break;
        case LinkTarget::ReadMemory8:
            c.BL(prelude_info.read_memory_8);
            break;
        case LinkTarget::ReadMemory16:
            c.BL(prelude_info.read_memory_16);
            break;
        case LinkTarget::ReadMemory32:
            c.BL(prelude_info.read_memory_32);
            break;
        case LinkTarget::ReadMemory64:
            c.BL(prelude_info.read_memory_64);
            break;
        case LinkTarget::ReadMemory128:
            c.BL(prelude_info.read_memory_128);
            break;
        case LinkTarget::WrappedReadMemory8:
            c.BL(prelude_info.wrapped_read_memory_8);
            break;
        case LinkTarget::WrappedReadMemory16:
            c.BL(prelude_info.wrapped_read_memory_16);
            break;
        case LinkTarget::WrappedReadMemory32:
            c.BL(prelude_info.wrapped_read_memory_32);
            break;
        case LinkTarget::WrappedReadMemory64:
            c.BL(prelude_info.wrapped_read_memory_64);
            break;
        case LinkTarget::WrappedReadMemory128:
            c.BL(prelude_info.wrapped_read_memory_128);
            break;
        case LinkTarget::ExclusiveReadMemory8:
            c.BL(prelude_info.exclusive_read_memory_8);
            break;
        case LinkTarget::ExclusiveReadMemory16:
            c.BL(prelude_info.exclusive_read_memory_16);
            break;
        case LinkTarget::ExclusiveReadMemory32:
            c.BL(prelude_info.exclusive_read_memory_32);
            break;
        case LinkTarget::ExclusiveReadMemory64:
            c.BL(prelude_info.exclusive_read_memory_64);
            break;
        case LinkTarget::ExclusiveReadMemory128:
            c.BL(prelude_info.exclusive_read_memory_128);
            break;
        case LinkTarget::WriteMemory8:
            c.BL(prelude_info.write_memory_8);
            break;
        case LinkTarget::WriteMemory16:
            c.BL(prelude_info.write_memory_16);
            break;
        case LinkTarget::WriteMemory32:
            c.BL(prelude_info.write_memory_32);
            break;
        case LinkTarget::WriteMemory64:
            c.BL(prelude_info.write_memory_64);
            break;
        case LinkTarget::WriteMemory128:
            c.BL(prelude_info.write_memory_128);
            break;
        case LinkTarget::WrappedWriteMemory8:
            c.BL(prelude_info.wrapped_write_memory_8);
            break;
        case LinkTarget::WrappedWriteMemory16:
            c.BL(prelude_info.wrapped_write_memory_16);
            break;
        case LinkTarget::WrappedWriteMemory32:
            c.BL(prelude_info.wrapped_write_memory_32);
            break;
        case LinkTarget::WrappedWriteMemory64:
            c.BL(prelude_info.wrapped_write_memory_64);
            break;
        case LinkTarget::WrappedWriteMemory128:
            c.BL(prelude_info.wrapped_write_memory_128);
            break;
        case LinkTarget::ExclusiveWriteMemory8:
            c.BL(prelude_info.exclusive_write_memory_8);
            break;
        case LinkTarget::ExclusiveWriteMemory16:
            c.BL(prelude_info.exclusive_write_memory_16);
            break;
        case LinkTarget::ExclusiveWriteMemory32:
            c.BL(prelude_info.exclusive_write_memory_32);
            break;
        case LinkTarget::ExclusiveWriteMemory64:
            c.BL(prelude_info.exclusive_write_memory_64);
            break;
        case LinkTarget::ExclusiveWriteMemory128:
            c.BL(prelude_info.exclusive_write_memory_128);
            break;
        case LinkTarget::CallSVC:
            c.BL(prelude_info.call_svc);
            break;
        case LinkTarget::ExceptionRaised:
            c.BL(prelude_info.exception_raised);
            break;
        case LinkTarget::InstructionSynchronizationBarrierRaised:
            c.BL(prelude_info.isb_raised);
            break;
        case LinkTarget::InstructionCacheOperationRaised:
            c.BL(prelude_info.ic_raised);
            break;
        case LinkTarget::DataCacheOperationRaised:
            c.BL(prelude_info.dc_raised);
            break;
        case LinkTarget::GetCNTPCT:
            c.BL(prelude_info.get_cntpct);
            break;
        case LinkTarget::AddTicks:
            c.BL(prelude_info.add_ticks);
            break;
        case LinkTarget::GetTicksRemaining:
            c.BL(prelude_info.get_ticks_remaining);
            break;
        default:
            ASSERT_FALSE("Invalid relocation target");
        }
    }

    for (const auto& [target_descriptor, link] : block_info.block_relocations) {
        const CodePtr site = block_info.entry_point + link.code_offset;
        Target& target = targets.FindOrAdd(target_descriptor);
        LinkBlockLink(site, target.code_offset != none ? CodeAt(target.code_offset) : nullptr, link.type);
        block_links.push_back({target.first_link, CodeOffset(site), static_cast<u32>(link.type)});
        target.first_link = static_cast<u32>(block_links.size() - 1);
    }
}

void AddressSpace::LinkBlockLink(CodePtr site, CodePtr target_ptr, BlockRelocationType type) {
    using namespace oaknut;
    using namespace oaknut::util;

    CodeGenerator c{mem.ptr(), mem.ptr()};
    c.set_xptr(reinterpret_cast<u32*>(site));

    switch (type) {
    case BlockRelocationType::Branch:
        if (target_ptr) {
            c.B((void*)target_ptr);
        } else {
            c.NOP();
        }
        break;
    case BlockRelocationType::MoveToScratch1:
        if (target_ptr) {
            c.ADRL(Xscratch1, (void*)target_ptr);
        } else {
            c.ADRL(Xscratch1, prelude_info.return_to_dispatcher);
        }
        break;
    default:
        ASSERT_FALSE("Invalid BlockRelocationType");
    }
}

void AddressSpace::RelinkForDescriptor(IR::LocationDescriptor target_descriptor, CodePtr target_ptr) {
    const Target* const target = targets.Find(target_descriptor);
    if (!target) {
        return;
    }
    for (u32 i = target->first_link; i != none; i = block_links[i].next) {
        const CodePtr site = CodeAt(block_links[i].code_offset);
        const auto type = static_cast<BlockRelocationType>(block_links[i].type);
        LinkBlockLink(site, target_ptr, type);
        mem.invalidate(reinterpret_cast<u32*>(site), type == BlockRelocationType::Branch ? 4 : 8);
    }
}

FakeCall AddressSpace::FastmemCallback(u64 host_pc) {
    {
        const auto host_ptr = mcl::bit_cast<CodePtr>(host_pc);

        const auto site = std::lower_bound(fastmem_sites.begin(), fastmem_sites.end(), host_ptr,
                                           [this](const FastmemSite& s, CodePtr pc) { return CodeAt(s.code_offset) < pc; });
        if (site == fastmem_sites.end() || CodeAt(site->code_offset) != host_ptr) {
            goto fail;
        }

        const FakeCall fc{.call_pc = mcl::bit_cast<u64>(CodeAt(site->fallback_offset))};

        if (site->recompile) {
            const IR::LocationDescriptor location = FindBlock(host_ptr)->location;
            fastmem_manager.MarkDoNotFastmem({location, unsigned{site->inst_name}});
            InvalidateBasicBlocks({location});
        }

        return fc;
    }

fail:
    fmt::print("dynarmic: Segfault happened within JITted code at host_pc = {:016x}\n", host_pc);
    fmt::print("Segfault wasn't at a fastmem patch location!\n");
    ASSERT_FALSE("segfault");
}

}  // namespace Dynarmic::Backend::Arm64
