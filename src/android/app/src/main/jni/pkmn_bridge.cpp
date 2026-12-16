// Copyright 2026 Azahar Emulator Project (Pokemon Y Fork)
// Licensed under GPLv3 or any later version

#include "jni/pkmn_bridge.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>

#include <fmt/format.h>
#include <jni.h>

#include "core/core.h"
#include "core/hle/kernel/kernel.h"
#include "core/hle/kernel/process.h"
#include "core/memory.h"

namespace {

constexpr u64 POKEY_USA_V10_TITLE_ID = 0x0004000000055E00ULL;

// code.bin static globals (USA v1.0, base 0x00100000)
constexpr VAddr ADDR_G_FRAMEWORK = 0x005E9E90;
constexpr VAddr ADDR_G_CROMGR = 0x005E9EF0;
constexpr VAddr CODE_BIN_START = 0x00100000;
constexpr VAddr CODE_BIN_END = 0x00600000;
constexpr u32 CRO0_MAGIC = 0x304F5243; // "CRO0"
constexpr VAddr CRO_GHIDRA_BASE = 0x00800000;

enum class PkmnScene : u64 {
    Unknown = 0,
    TitleOrIntro = 1,
    OverworldFree = 2,
    OverworldBusy = 3,
    OverworldXMenu = 4,
    OverworldSubTouch = 5,
    BattleCommand = 6,
    BattleMove = 7,
    BattleTarget = 8,
    BattlePartyBagYesNo = 9,
    BattleAnimWait = 10,
    SubAppTouch = 11,
    CutsceneTopOnly = 12,
};

std::atomic<u64> g_pkmn_state{0};
std::atomic<u64> g_pkmn_moves_packed{0};
std::mutex g_debug_mutex;
std::string g_debug_text{"Waiting for Pokemon Y..."};

std::chrono::steady_clock::time_point g_last_poll{};
std::chrono::steady_clock::time_point g_last_debug_fmt{};

bool SafeRead8(Memory::MemorySystem& mem, const Kernel::Process& proc, VAddr addr, u8& out) {
    if (addr < CODE_BIN_START || !mem.IsValidVirtualAddress(proc, addr)) {
        return false;
    }
    out = mem.Read8(proc, addr);
    return true;
}

bool SafeRead16(Memory::MemorySystem& mem, const Kernel::Process& proc, VAddr addr, u16& out) {
    if (addr < CODE_BIN_START || !mem.IsValidVirtualAddress(proc, addr) ||
        !mem.IsValidVirtualAddress(proc, addr + 1)) {
        return false;
    }
    out = mem.Read16(proc, addr);
    return true;
}

bool SafeRead32(Memory::MemorySystem& mem, const Kernel::Process& proc, VAddr addr, u32& out) {
    if (addr < CODE_BIN_START || !mem.IsValidVirtualAddress(proc, addr) ||
        !mem.IsValidVirtualAddress(proc, addr + 3)) {
        return false;
    }
    out = mem.Read32(proc, addr);
    return true;
}

std::string SafeReadAscii(Memory::MemorySystem& mem, const Kernel::Process& proc, VAddr addr,
                          std::size_t max_len = 32) {
    std::string s;
    s.reserve(max_len);
    for (std::size_t i = 0; i < max_len; ++i) {
        u8 ch = 0;
        if (!SafeRead8(mem, proc, addr + static_cast<VAddr>(i), ch) || ch == 0) {
            break;
        }
        if (ch < 0x20 || ch > 0x7E) {
            break;
        }
        s.push_back(static_cast<char>(ch));
    }
    return s;
}

struct CroInfo {
    VAddr base = 0;
    u32 size = 0;
    std::string name;
};

bool ResolveCroForVtable(Memory::MemorySystem& mem, const Kernel::Process& proc, VAddr cro_mgr,
                         VAddr vtable, CroInfo& out) {
    u32 count = 0;
    u32 bases_ptr = 0;
    if (!SafeRead32(mem, proc, cro_mgr + 0x20, count) ||
        !SafeRead32(mem, proc, cro_mgr + 0x0C, bases_ptr)) {
        return false;
    }
    if (count == 0 || count > 64 || bases_ptr == 0) {
        return false;
    }
    for (u32 i = 0; i < count; ++i) {
        u32 cro_base = 0;
        if (!SafeRead32(mem, proc, bases_ptr + i * 4, cro_base) || cro_base == 0) {
            continue;
        }
        u32 magic = 0;
        u32 file_size = 0;
        if (!SafeRead32(mem, proc, cro_base + 0x80, magic) || magic != CRO0_MAGIC) {
            continue;
        }
        if (!SafeRead32(mem, proc, cro_base + 0x90, file_size) || file_size == 0) {
            continue;
        }
        if (vtable >= cro_base && vtable < cro_base + file_size) {
            out.base = cro_base;
            out.size = file_size;
            u32 mod_name_va = 0;
            if (SafeRead32(mem, proc, cro_base + 0xC0, mod_name_va) && mod_name_va != 0) {
                if (mod_name_va < cro_base) {
                    mod_name_va += cro_base; // handle unrelocated offset fallback
                }
                out.name = SafeReadAscii(mem, proc, mod_name_va, 32);
            }
            return true;
        }
    }
    return false;
}

std::shared_ptr<Kernel::Process> FindPokeYProcess(Core::System& system) {
    const auto processes = system.Kernel().GetProcessList();
    for (const auto& proc : processes) {
        if (proc && proc->codeset && proc->codeset->program_id == POKEY_USA_V10_TITLE_ID) {
            return proc;
        }
    }
    return nullptr;
}

u64 PackState(PkmnScene scene, u8 rule, bool is_wild, bool can_mega, bool mega_toggled,
              bool already_mega, u8 active_pos, u8 move_count, u8 hp_pct,
              const std::array<u8, 4>& pps, bool is_fading, bool is_pokey) {
    u64 v = static_cast<u64>(scene) & 0xFULL;
    v |= (static_cast<u64>(rule & 0x7) << 4);
    v |= (static_cast<u64>(is_wild ? 1 : 0) << 7);
    v |= (static_cast<u64>(can_mega ? 1 : 0) << 8);
    v |= (static_cast<u64>(mega_toggled ? 1 : 0) << 9);
    v |= (static_cast<u64>(already_mega ? 1 : 0) << 10);
    v |= (static_cast<u64>(active_pos & 0x3) << 11);
    v |= (static_cast<u64>(move_count & 0x7) << 13);
    v |= (static_cast<u64>(hp_pct) << 16);
    v |= (static_cast<u64>(pps[0]) << 24);
    v |= (static_cast<u64>(pps[1]) << 32);
    v |= (static_cast<u64>(pps[2]) << 40);
    v |= (static_cast<u64>(pps[3]) << 48);
    v |= (static_cast<u64>(is_fading ? 1 : 0) << 56);
    v |= (static_cast<u64>(is_pokey ? 1 : 0) << 57);
    return v;
}

} // namespace

namespace PkmnBridge {

void Reset() {
    g_pkmn_state.store(0, std::memory_order_relaxed);
    g_pkmn_moves_packed.store(0, std::memory_order_relaxed);
    std::scoped_lock lock(g_debug_mutex);
    g_debug_text = "Emulation stopped";
}

void Tick(Core::System& system) {
    const auto now = std::chrono::steady_clock::now();
    if (now - g_last_poll < std::chrono::milliseconds(33)) {
        return;
    }
    g_last_poll = now;

    if (!system.IsPoweredOn()) {
        return;
    }

    const auto proc = FindPokeYProcess(system);
    if (!proc) {
        g_pkmn_state.store(0, std::memory_order_relaxed);
        g_pkmn_moves_packed.store(0, std::memory_order_relaxed);
        return;
    }

    auto& mem = system.Memory();
    VAddr framework = 0;
    VAddr cro_mgr = 0;
    if (!SafeRead32(mem, *proc, ADDR_G_FRAMEWORK, framework) || framework == 0 ||
        !SafeRead32(mem, *proc, ADDR_G_CROMGR, cro_mgr) || cro_mgr == 0) {
        g_pkmn_state.store(PackState(PkmnScene::Unknown, 0, false, false, false, false, 0, 0, 0,
                                     {0, 0, 0, 0}, false, true),
                           std::memory_order_relaxed);
        return;
    }

    VAddr proc_mgr = 0;
    VAddr top_node = 0;
    VAddr fade_mgr = 0;
    VAddr applet_stack = 0;
    SafeRead32(mem, *proc, framework + 0x14, proc_mgr);
    SafeRead32(mem, *proc, framework + 0x18, applet_stack);
    SafeRead32(mem, *proc, framework + 0x30, fade_mgr);

    u8 fade_flag = 0;
    if (fade_mgr != 0) {
        SafeRead8(mem, *proc, fade_mgr + 0x4C, fade_flag);
    }
    const bool is_fading = (fade_flag != 0);

    if (proc_mgr == 0 || !SafeRead32(mem, *proc, proc_mgr + 0x10, top_node) || top_node == 0) {
        return;
    }

    u8 node_state = 0;
    VAddr base_proc = 0;
    VAddr proc_vtable = 0;
    SafeRead8(mem, *proc, top_node + 0x00, node_state);
    SafeRead32(mem, *proc, top_node + 0x0C, base_proc);
    if (base_proc == 0 || !SafeRead32(mem, *proc, base_proc + 0x00, proc_vtable)) {
        return;
    }

    CroInfo cro{};
    const bool in_cro = ResolveCroForVtable(mem, *proc, cro_mgr, proc_vtable, cro);
    const VAddr ghidra_vtable =
        in_cro ? (CRO_GHIDRA_BASE + (proc_vtable - cro.base)) : proc_vtable;

    PkmnScene scene = PkmnScene::Unknown;
    u8 battle_rule = 0;
    bool is_wild = false;
    bool can_mega = false;
    bool mega_toggled = false;
    bool already_mega = false;
    u8 active_pos = 0;
    u8 move_count = 0;
    u8 hp_pct = 0;
    std::array<u8, 4> pps{0, 0, 0, 0};
    std::array<u16, 4> move_ids{0, 0, 0, 0};

    // Telemetry extras
    u32 main_phase = 0;
    u8 ui_act = 0, ui_list = 0, ui_pokesel = 0, ui_bag = 0, ui_yesno = 0;
    u8 btl_client_state = 0;
    u16 field_state = 0;
    VAddr sub_vtable_norm = 0;
    u32 app_evt = 0;

    if (node_state != 2) {
        scene = PkmnScene::Unknown;
    } else if (ghidra_vtable == 0x008DADAC) {
        // DllBattle: btl::BattleMainProc
        SafeRead32(mem, *proc, base_proc + 0x40, main_phase);
        VAddr main_mod = 0;
        SafeRead32(mem, *proc, base_proc + 0x3C, main_mod);
        if (main_phase != 1 || main_mod == 0) {
            scene = PkmnScene::BattleAnimWait;
        } else {
            VAddr btl_param = 0;
            VAddr view_sys = 0;
            SafeRead32(mem, *proc, main_mod + 0x10, btl_param);
            SafeRead32(mem, *proc, main_mod + 0x14, view_sys);

            u8 competitor = 0;
            if (btl_param != 0) {
                SafeRead8(mem, *proc, btl_param + 0x00, competitor);
                SafeRead8(mem, *proc, btl_param + 0x01, battle_rule);
                is_wild = (competitor == 0);
            }

            u8 cid = 0;
            SafeRead8(mem, *proc, main_mod + 0x815, cid);
            if (cid < 4) {
                u8 am = 0;
                SafeRead8(mem, *proc, main_mod + 0x84 + cid, am);
                already_mega = (am != 0);

                VAddr btl_client = 0;
                if (SafeRead32(mem, *proc, main_mod + 0x828 + cid * 4, btl_client) &&
                    btl_client != 0) {
                    SafeRead8(mem, *proc, btl_client + 0x92, btl_client_state);
                    SafeRead8(mem, *proc, btl_client + 0xBD, active_pos);
                    VAddr party_base = 0;
                    if (SafeRead32(mem, *proc, btl_client + 0xB8, party_base) &&
                        party_base != 0) {
                        VAddr poke = 0;
                        const u8 pos_idx = (active_pos < 3) ? active_pos : 0;
                        if (SafeRead32(mem, *proc, party_base + pos_idx * 4, poke) && poke != 0) {
                            u16 cur_hp = 0, max_hp = 0;
                            SafeRead16(mem, *proc, poke + 0x0E, cur_hp);
                            SafeRead16(mem, *proc, poke + 0x10, max_hp);
                            if (max_hp > 0) {
                                hp_pct = static_cast<u8>(
                                    std::min<u32>(100, (static_cast<u32>(cur_hp) * 100U) / max_hp));
                            }
                            SafeRead8(mem, *proc, poke + 0x152, move_count);
                            if (move_count > 4) {
                                move_count = 4;
                            }
                            for (u8 i = 0; i < move_count; ++i) {
                                const VAddr m_addr = poke + 0x116 + i * 0x0E;
                                SafeRead16(mem, *proc, m_addr + 0x00, move_ids[i]);
                                SafeRead8(mem, *proc, m_addr + 0x02, pps[i]);
                            }
                        }
                    }
                }
            }

            VAddr ui_work = 0;
            if (view_sys != 0 && SafeRead32(mem, *proc, view_sys + 0x190, ui_work) &&
                ui_work != 0) {
                SafeRead8(mem, *proc, ui_work + 0x93, ui_act);
                SafeRead8(mem, *proc, ui_work + 0xF0, ui_list);
                SafeRead8(mem, *proc, ui_work + 0x1B3, ui_pokesel);
                SafeRead8(mem, *proc, ui_work + 0x1E8, ui_bag);
                SafeRead8(mem, *proc, ui_work + 0x244, ui_yesno);

                if (ui_yesno != 0 || ui_bag != 0 || ui_pokesel != 0 || ui_list != 0) {
                    scene = PkmnScene::BattlePartyBagYesNo;
                } else if (ui_act == 1) {
                    scene = PkmnScene::BattleCommand;
                } else if (ui_act == 2) {
                    scene = PkmnScene::BattleMove;
                    VAddr sub_ui = 0;
                    if (SafeRead32(mem, *proc, ui_work + 0x88, sub_ui) && sub_ui != 0) {
                        u8 d5 = 0, d6 = 0, d7 = 0;
                        SafeRead8(mem, *proc, sub_ui + 0xD5, d5);
                        SafeRead8(mem, *proc, sub_ui + 0xD6, d6);
                        SafeRead8(mem, *proc, sub_ui + 0xD7, d7);
                        can_mega = (d5 != 0) && (d6 != 0) && (d7 == 0);
                    }
                    u8 mt = 0;
                    const u8 pos_idx = (active_pos < 3) ? active_pos : 0;
                    SafeRead8(mem, *proc, ui_work + 0x5C + 0x43 + pos_idx, mt);
                    mega_toggled = (mt != 0);
                } else if (ui_act == 3) {
                    scene = PkmnScene::BattleTarget;
                } else {
                    scene = PkmnScene::BattleAnimWait;
                }
            } else {
                scene = PkmnScene::BattleAnimWait;
            }
        }
    } else if (ghidra_vtable == 0x009054B0) {
        // DllField: field::FieldmapProc
        VAddr field_sys = 0;
        if (SafeRead32(mem, *proc, base_proc + 0x24, field_sys) && field_sys != 0) {
            SafeRead16(mem, *proc, field_sys + 0xCC, field_state);
            VAddr sub_mgr = 0;
            SafeRead32(mem, *proc, field_sys + 0x154, sub_mgr);
            if (sub_mgr != 0) {
                VAddr sub_pm = 0;
                VAddr sub_top = 0;
                VAddr sub_proc = 0;
                VAddr sub_vt = 0;
                if (SafeRead32(mem, *proc, sub_mgr + 0x00, sub_pm) && sub_pm != 0 &&
                    SafeRead32(mem, *proc, sub_pm + 0x10, sub_top) && sub_top != 0 &&
                    SafeRead32(mem, *proc, sub_top + 0x0C, sub_proc) && sub_proc != 0 &&
                    SafeRead32(mem, *proc, sub_proc + 0x00, sub_vt) && sub_vt != 0) {
                    sub_vtable_norm =
                        in_cro ? (CRO_GHIDRA_BASE + (sub_vt - cro.base)) : sub_vt;
                }
            }

            if (sub_vtable_norm == 0x00908F04) {
                scene = PkmnScene::OverworldXMenu;
            } else if (sub_vtable_norm == 0x00908F8C || sub_vtable_norm == 0x00908EF0 ||
                       sub_vtable_norm == 0x00908EB0) {
                scene = PkmnScene::OverworldSubTouch;
            } else {
                u8 app_active = 0;
                if (applet_stack != 0) {
                    SafeRead32(mem, *proc, applet_stack + 0x00, app_evt);
                    SafeRead8(mem, *proc, applet_stack + 0x0C, app_active);
                }
                VAddr field_player = 0;
                u32 player_lock = 0;
                if (SafeRead32(mem, *proc, field_sys + 0x158, field_player) && field_player != 0) {
                    SafeRead32(mem, *proc, field_player + 0xC18, player_lock);
                }
                if (field_state == 4 && app_evt == 0 && app_active == 0 && !is_fading &&
                    player_lock != 1) {
                    scene = PkmnScene::OverworldFree;
                } else {
                    scene = PkmnScene::OverworldBusy;
                }
            }
        }
    } else if (ghidra_vtable == 0x0081E354 || ghidra_vtable == 0x0081E310 ||
               ghidra_vtable == 0x00802284 || ghidra_vtable == 0x008021D0 ||
               ghidra_vtable == 0x0080B9F8) {
        scene = PkmnScene::TitleOrIntro;
    } else if (ghidra_vtable == 0x008042AC || ghidra_vtable == 0x00802108 ||
               ghidra_vtable == 0x008033A0) {
        scene = PkmnScene::CutsceneTopOnly;
    } else {
        scene = PkmnScene::SubAppTouch;
    }

    const u64 packed_moves = static_cast<u64>(move_ids[0]) |
                             (static_cast<u64>(move_ids[1]) << 16) |
                             (static_cast<u64>(move_ids[2]) << 32) |
                             (static_cast<u64>(move_ids[3]) << 48);
    g_pkmn_moves_packed.store(packed_moves, std::memory_order_relaxed);
    g_pkmn_state.store(PackState(scene, battle_rule, is_wild, can_mega, mega_toggled, already_mega,
                                 active_pos, move_count, hp_pct, pps, is_fading, true),
                       std::memory_order_relaxed);

    if (now - g_last_debug_fmt >= std::chrono::milliseconds(180)) {
        g_last_debug_fmt = now;
        std::string msg = fmt::format(
            "Scene={} CRO={}({:#x}) vt={:#x} st={}\n"
            "Fade={} Applet={:#x} FldSt={} SubVt={:#x}\n"
            "BtlPh={} Rule={} Wild={} Cli={} Pos={} HP={}% Mega={}/{}/{}\n"
            "UI[act={} lst={} ps={} bag={} yn={}]\n"
            "M0={}:{} M1={}:{} M2={}:{} M3={}:{}",
            static_cast<u32>(scene), cro.name.empty() ? "static" : cro.name, cro.base,
            ghidra_vtable, node_state, fade_flag, app_evt, field_state, sub_vtable_norm,
            main_phase, battle_rule, is_wild ? 1 : 0, btl_client_state, active_pos, hp_pct,
            can_mega ? 1 : 0, mega_toggled ? 1 : 0, already_mega ? 1 : 0, ui_act, ui_list,
            ui_pokesel, ui_bag, ui_yesno, move_ids[0], pps[0], move_ids[1], pps[1], move_ids[2],
            pps[2], move_ids[3], pps[3]);
        std::scoped_lock lock(g_debug_mutex);
        g_debug_text = std::move(msg);
    }
}

} // namespace PkmnBridge

extern "C" {

jlong Java_org_citra_citra_1emu_NativeLibrary_getPkmnState([[maybe_unused]] JNIEnv* env,
                                                          [[maybe_unused]] jclass clazz) {
    return static_cast<jlong>(g_pkmn_state.load(std::memory_order_relaxed));
}

jlong Java_org_citra_citra_1emu_NativeLibrary_getPkmnMovesPacked([[maybe_unused]] JNIEnv* env,
                                                                [[maybe_unused]] jclass clazz) {
    return static_cast<jlong>(g_pkmn_moves_packed.load(std::memory_order_relaxed));
}

jstring Java_org_citra_citra_1emu_NativeLibrary_getPkmnDebugText(JNIEnv* env,
                                                                 [[maybe_unused]] jclass clazz) {
    std::string copy;
    {
        std::scoped_lock lock(g_debug_mutex);
        copy = g_debug_text;
    }
    return env->NewStringUTF(copy.c_str());
}

} // extern "C"
