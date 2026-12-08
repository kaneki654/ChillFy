#!/usr/bin/env python3
"""spotify-uzi - one file, standalone Spotify patcher (DLL, no custom XPA).
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

# ------------------------------------------------------------------ native
# The payload is C. It is carried here verbatim so this file runs on its
# own: the sources are written to %LOCALAPPDATA%\SpotDev\src and compiled
# with MinGW-w64 on first use. Edit them here, then delete the build dir.

EMBED = {
    "dllmain.c": r"""/* SpotDev chrome_elf.dll proxy.
 *
 * Spotify.exe imports chrome_elf.dll, so a DLL of ours in the install root is
 * loaded into every process the client starts, before its main(). Every export
 * below is forwarded to the real chrome_elf.dll, renamed chrome_elf_orig.dll.
 *
 * In the browser process only, we hook CreateFileW through the import tables
 * (and through LdrDllNotification for modules loaded later). When Spotify asks
 * for Apps\xpui.spa we hand it a copy patched in memory: the block from
 * %LOCALAPPDATA%\SpotDev\payload.html is injected into index.html, everything
 * else is copied compressed byte for byte. The archive on disk is never
 * touched, so reverting is deleting this DLL (or letting the patcher do it).
 */
#include <windows.h>
#include <tlhelp32.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "spa_patch.h"

#define LOG_MAX (256 * 1024)

static HMODULE g_self;
static wchar_t g_dir[MAX_PATH];
static wchar_t g_data[MAX_PATH];
static wchar_t g_payload[MAX_PATH];
static wchar_t g_temp[MAX_PATH];
static char *g_payload_data;
static size_t g_payload_len;
static int g_hook_ready;
static CRITICAL_SECTION g_lock;
static int g_lock_ready;
static void *g_real_createfile;

typedef HANDLE(WINAPI *pfCreateFileW)(LPCWSTR, DWORD, DWORD, LPSECURITY_ATTRIBUTES,
                                      DWORD, DWORD, HANDLE);

typedef struct {
    USHORT Length;
    USHORT MaximumLength;
    PWSTR Buffer;
} SdUnicodeString;

typedef struct {
    BYTE Reserved[0x40];
    PVOID Reserved3[4];
    PVOID ProcessEnvironmentBlock;
} SD_TEB;

typedef struct {
    BYTE Reserved1[2];
    BYTE BeingDebugged;
    BYTE Reserved2[1];
    PVOID Reserved3[2];
    PVOID Ldr;
} SD_PEB;

typedef struct {
    LIST_ENTRY InLoadOrderLinks;
    LIST_ENTRY InMemoryOrderLinks;
    LIST_ENTRY InInitializationOrderLinks;
    PVOID DllBase;
    PVOID EntryPoint;
    ULONG SizeOfImage;
    SdUnicodeString FullDllName;
    SdUnicodeString BaseDllName;
} SD_LDR_ENTRY;

typedef struct {
    ULONG Length;
    BOOLEAN Initialized;
    PVOID SsHandle;
    LIST_ENTRY InLoadOrderModuleList;
    LIST_ENTRY InMemoryOrderModuleList;
    LIST_ENTRY InInitializationOrderModuleList;
} SD_LDR_DATA;

/* ------------------------------------------------------------------ logging */

static void logline(const char *fmt, ...)
{
    wchar_t logpath[MAX_PATH];
    char line[1024];
    va_list ap;
    int n;
    FILE *f;
    _snwprintf(logpath, MAX_PATH, L"%s\\spotdev.log", g_data);
    logpath[MAX_PATH - 1] = 0;
    va_start(ap, fmt);
    n = _vsnprintf(line, sizeof line - 2, fmt, ap);
    va_end(ap);
    if (n < 0) {
        return;
    }
    line[n] = '\n';
    line[n + 1] = 0;
    f = _wfopen(logpath, L"ab");
    if (!f) {
        return;
    }
    if (ftell(f) < LOG_MAX) {
        fwrite(line, 1, (size_t)n + 1, f);
    }
    fclose(f);
}

/* ------------------------------------------------------------------- string */

static int ends_with_ci(const wchar_t *s, const wchar_t *suffix)
{
    size_t ls = wcslen(s), lx = wcslen(suffix);
    return ls >= lx && _wcsicmp(s + ls - lx, suffix) == 0;
}

/* ---------------------------------------------------------------- payload */

static int load_payload(void)
{
    FILE *f;
    long n;
    wchar_t path[MAX_PATH];
    _snwprintf(path, MAX_PATH, L"%s\\payload.html", g_data);
    path[MAX_PATH - 1] = 0;
    f = _wfopen(path, L"rb");
    if (!f) {
        logline("payload missing: %ls", path);
        return 0;
    }
    fseek(f, 0, SEEK_END);
    n = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (n <= 0) {
        fclose(f);
        logline("payload empty");
        return 0;
    }
    g_payload_data = (char *)malloc((size_t)n + 1);
    if (!g_payload_data || fread(g_payload_data, 1, (size_t)n, f) != (size_t)n) {
        fclose(f);
        logline("payload unreadable");
        return 0;
    }
    fclose(f);
    g_payload_data[n] = 0;
    g_payload_len = (size_t)n;
    wcscpy(g_payload, path);
    return 1;
}

/* Leftover scratch archives from a force-killed session. */
static void sweep_temp(void)
{
    wchar_t pattern[MAX_PATH];
    WIN32_FIND_DATAW fd;
    HANDLE h;

    _snwprintf(pattern, MAX_PATH, L"%s\\spotdev-*-xpui.spa", g_data);
    pattern[MAX_PATH - 1] = 0;
    h = FindFirstFileW(pattern, &fd);
    if (h == INVALID_HANDLE_VALUE) {
        return;
    }
    do {
        const wchar_t *pid = fd.cFileName + 8;      /* "spotdev-" */
        DWORD id = (DWORD)_wtoi(pid);
        HANDLE proc;
        int alive;
        if (!id || id == GetCurrentProcessId()) {
            continue;
        }
        proc = OpenProcess(SYNCHRONIZE, FALSE, id);
        alive = proc && WaitForSingleObject(proc, 0) != WAIT_OBJECT_0;
        if (proc) {
            CloseHandle(proc);
        }
        if (!alive) {
            wchar_t full[MAX_PATH];
            _snwprintf(full, MAX_PATH, L"%s\\%s", g_data, fd.cFileName);
            full[MAX_PATH - 1] = 0;
            DeleteFileW(full);
        }
    } while (FindNextFileW(h, &fd));
    FindClose(h);
}

/* -------------------------------------------------------------- spa rebuild */

static unsigned char *read_all(const wchar_t *path, size_t *len)
{
    HANDLE h;
    LARGE_INTEGER size;
    unsigned char *buf;
    DWORD got = 0;
    pfCreateFileW real = (pfCreateFileW)g_real_createfile;

    if (!real) {
        return NULL;
    }
    h = real(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL,
             OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) {
        return NULL;
    }
    if (!GetFileSizeEx(h, &size) || size.QuadPart <= 0 || size.QuadPart > (1LL << 31)) {
        CloseHandle(h);
        return NULL;
    }
    buf = (unsigned char *)malloc((size_t)size.QuadPart);
    if (!buf) {
        CloseHandle(h);
        return NULL;
    }
    if (!ReadFile(h, buf, (DWORD)size.QuadPart, &got, NULL) || got != (DWORD)size.QuadPart) {
        free(buf);
        CloseHandle(h);
        return NULL;
    }
    CloseHandle(h);
    *len = (size_t)got;
    return buf;
}

static int build_patched(const wchar_t *src)
{
    size_t inlen = 0, outlen = 0;
    unsigned char *in, *out = NULL;
    HANDLE h;
    DWORD wrote = 0;
    int ok;

    in = read_all(src, &inlen);
    if (!in) {
        logline("cannot read %ls", src);
        return 0;
    }
    if (spa_patch(in, inlen, g_payload_data, g_payload_len, &out, &outlen) != 0) {
        logline("spa_patch failed on %lu bytes", (unsigned long)inlen);
        free(in);
        return 0;
    }
    free(in);

    EnterCriticalSection(&g_lock);
    _snwprintf(g_temp, MAX_PATH, L"%s\\spotdev-%lu-xpui.spa", g_data,
               (unsigned long)GetCurrentProcessId());
    g_temp[MAX_PATH - 1] = 0;
    h = CreateFileW(g_temp, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_ALWAYS,
                    FILE_ATTRIBUTE_NORMAL, NULL);
    ok = h != INVALID_HANDLE_VALUE;
    if (ok) {
        ok = WriteFile(h, out, (DWORD)outlen, &wrote, NULL) != 0 && wrote == (DWORD)outlen;
        CloseHandle(h);
    }
    LeaveCriticalSection(&g_lock);
    free(out);
    if (!ok) {
        logline("cannot write patched archive");
        return 0;
    }
    logline("patched xpui.spa: %lu -> %lu bytes", (unsigned long)inlen,
            (unsigned long)outlen);
    return 1;
}

/* ---------------------------------------------------------------- the hook */

static HANDLE WINAPI detour_CreateFileW(LPCWSTR name, DWORD access, DWORD share,
                                        LPSECURITY_ATTRIBUTES sa, DWORD disp,
                                        DWORD flags, HANDLE tmpl)
{
    pfCreateFileW real = (pfCreateFileW)g_real_createfile;

    if (!real) {
        SetLastError(ERROR_INVALID_FUNCTION);
        return INVALID_HANDLE_VALUE;
    }
    if (name) {
        static volatile LONG g_seen = 0;
        LONG n = InterlockedIncrement(&g_seen);
        if (n <= 80 || ends_with_ci(name, L".spa")) {
            logline("CFW#%ld: %ls", (long)n, name);
        }
    }
    if (name && g_payload_data &&
        !(access & (GENERIC_WRITE | FILE_WRITE_DATA | FILE_APPEND_DATA | DELETE)) &&
        ends_with_ci(name, L"xpui.spa")) {
        EnterCriticalSection(&g_lock);
        if ((g_temp[0] == 0 || GetFileAttributesW(g_temp) == INVALID_FILE_ATTRIBUTES) &&
            build_patched(name)) {
            logline("serving patched archive for %ls", name);
        }
        LeaveCriticalSection(&g_lock);
        if (g_temp[0] != 0 && GetFileAttributesW(g_temp) != INVALID_FILE_ATTRIBUTES) {
            return real(g_temp, access, share | FILE_SHARE_READ, sa, disp, flags, tmpl);
        }
    }
    return real(name, access, share, sa, disp, flags, tmpl);
}

/* Replace CreateFileW entries in one module's import table, by name. */
static void hook_module(HMODULE mod)
{
    unsigned char *base = (unsigned char *)mod;
    IMAGE_DOS_HEADER *dos;
    IMAGE_NT_HEADERS *nt;
    IMAGE_IMPORT_DESCRIPTOR *imp;
    unsigned char *image_end;
    DWORD import_rva, old;

    if (!mod) {
        return;
    }
    do {
        dos = (IMAGE_DOS_HEADER *)base;
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) {
            return;
        }
        nt = (IMAGE_NT_HEADERS *)(base + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE) {
            return;
        }
        image_end = base + nt->OptionalHeader.SizeOfImage;
        import_rva = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT].VirtualAddress;
        if (!import_rva ||
            nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT].Size == 0) {
            return;
        }
        imp = (IMAGE_IMPORT_DESCRIPTOR *)(base + import_rva);
        for (; (unsigned char *)imp + sizeof *imp <= image_end && imp->Name; imp++) {
            IMAGE_THUNK_DATA *thunk, *names;
            if (!imp->FirstThunk || (unsigned char *)(base + imp->FirstThunk) >= image_end) {
                continue;
            }
            thunk = (IMAGE_THUNK_DATA *)(base + imp->FirstThunk);
            names = imp->OriginalFirstThunk
                        ? (IMAGE_THUNK_DATA *)(base + imp->OriginalFirstThunk)
                        : thunk;
            for (; (unsigned char *)(names + 1) <= image_end && names->u1.AddressOfData;
                 names++, thunk++) {
                IMAGE_IMPORT_BY_NAME *by_name;
                if (names->u1.Ordinal & IMAGE_ORDINAL_FLAG64) {
                    continue;
                }
                if ((unsigned char *)(base + (DWORD)names->u1.AddressOfData) + 2 >= image_end) {
                    continue;
                }
                by_name = (IMAGE_IMPORT_BY_NAME *)(base + (DWORD)names->u1.AddressOfData);
                if (strncmp((const char *)by_name->Name, "CreateFileW", 12) != 0) {
                    continue;
                }
                if ((void *)thunk->u1.Function == (void *)detour_CreateFileW) {
                    continue;
                }
                if (VirtualProtect(&thunk->u1.Function, sizeof(void *), PAGE_READWRITE, &old)) {
                    thunk->u1.Function = (ULONG_PTR)detour_CreateFileW;
                    VirtualProtect(&thunk->u1.Function, sizeof(void *), old, &old);
                    g_hook_ready = 1;
                }
            }
        }
    } while (0);
}

static int patch_named(const wchar_t *dll)
{
    HMODULE mod = GetModuleHandleW(dll);
    DWORD before = (DWORD)g_hook_ready;
    if (!mod) {
        return 0;
    }
    g_hook_ready = 0;
    hook_module(mod);
    if (g_hook_ready) {
        logline("hooked %ls", dll);
        g_hook_ready = 1;
        return 1;
    }
    g_hook_ready = before;
    return 0;
}

/* Poll for the modules that actually read the app archive. Chromium resolves
   imports during load, so patching right after the load notification can be
   undone by the loader; a short poll is simpler and race free. */
static void hook_all_modules(int verbose)
{
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE, GetCurrentProcessId());
    MODULEENTRY32W me;
    size_t dlen = wcslen(g_dir);
    if (snap == INVALID_HANDLE_VALUE) {
        logline("module snapshot failed (%lu)", (unsigned long)GetLastError());
        return;
    }
    me.dwSize = sizeof me;
    if (Module32FirstW(snap, &me)) {
        do {
            if ((HMODULE)me.modBaseAddr == g_self) {
                continue;
            }
            /* only install-dir modules: never walk a system DLL's import table */
            if (dlen == 0 || _wcsnicmp(me.szExePath, g_dir, dlen) != 0) {
                continue;
            }
            if (verbose) {
                logline("hooking module %ls", me.szModule);
            }
            hook_module((HMODULE)me.modBaseAddr);
        } while (Module32NextW(snap, &me));
    }
    CloseHandle(snap);
}

static void hook_known(int rounds)
{
    int i;
    for (i = 0; i < rounds; i++) {
        hook_all_modules(i == 0);
        if (g_hook_ready) {
            logline("hook pass done (hook_ready=1)");
            return;
        }
        Sleep(100);
    }
    logline("hook pass done (hook_ready=%d)", g_hook_ready);
}

/* ------------------------------------------------- late module notification */

#define LDR_DLL_NOTIFICATION_REASON_LOADED 1

typedef struct {
    ULONG Flags;
    const SdUnicodeString *FullDllName;
    const SdUnicodeString *BaseDllName;
    PVOID DllBase;
    ULONG SizeOfImage;
} DLL_LOAD_DATA;

typedef union {
    ULONG Flags;
    DLL_LOAD_DATA Loaded;
} DLL_NOTIFY_DATA;

typedef VOID(CALLBACK *pfNotify)(ULONG, const DLL_NOTIFY_DATA *, PVOID);

static VOID CALLBACK on_dll_loaded(ULONG reason, const DLL_NOTIFY_DATA *data, PVOID ctx)
{
    (void)ctx;
    if (reason == LDR_DLL_NOTIFICATION_REASON_LOADED && data && data->Loaded.DllBase) {
        hook_module((HMODULE)data->Loaded.DllBase);
    }
}

static void watch_modules(void)
{
    HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
    void *cookie = NULL;
    typedef LONG(NTAPI *pfReg)(ULONG, pfNotify, PVOID, PVOID *);
    pfReg reg;

    if (!ntdll) {
        return;
    }
    reg = (pfReg)(void *)GetProcAddress(ntdll, "LdrRegisterDllNotification");
    if (reg) {
        reg(0, on_dll_loaded, NULL, &cookie);
    }
}

/* ------------------------------------------------------------------- init */

static DWORD WINAPI init_thread(LPVOID unused)
{
    wchar_t *cmdline;
    (void)unused;

    InitializeCriticalSection(&g_lock);
    g_lock_ready = 1;
    logline("init thread up");

    cmdline = GetCommandLineW();
    {
        const wchar_t *t = cmdline ? wcsstr(cmdline, L"--type=") : NULL;
        if (t) {
            logline("child process (%.24ls)", t);
        } else {
            logline("browser process");
        }
    }

    if (!load_payload()) {
        return 0;
    }
    logline("payload loaded (%lu bytes)", (unsigned long)g_payload_len);
    g_real_createfile = (void *)GetProcAddress(GetModuleHandleW(L"kernel32.dll"),
                                               "CreateFileW");
    if (!g_real_createfile) {
        logline("no CreateFileW");
        return 0;
    }
    logline("real CreateFileW resolved");
    watch_modules();
    logline("module watch armed");
    sweep_temp();
    hook_known(200);
    logline("hook pass done (hook_ready=%d)", g_hook_ready);
    return 0;
}

BOOL WINAPI DllMain(HINSTANCE inst, DWORD reason, LPVOID reserved)
{
    (void)reserved;
    if (reason == DLL_PROCESS_ATTACH) {
        wchar_t *slash;
        g_self = inst;
        DisableThreadLibraryCalls(inst);
        GetModuleFileNameW(inst, g_dir, MAX_PATH);
        slash = wcsrchr(g_dir, L'\\');
        if (slash) {
            *slash = 0;
        }
        /* payload, log and the scratch archive live in the caller's data dir */
        if (GetEnvironmentVariableW(L"LOCALAPPDATA", g_data, MAX_PATH)) {
            wcscat(g_data, L"\\SpotDev");
            CreateDirectoryW(g_data, NULL);
        } else {
            wcscpy(g_data, g_dir);
        }
        CloseHandle(CreateThread(NULL, 0, init_thread, NULL, 0, NULL));
    } else if (reason == DLL_PROCESS_DETACH) {
        if (g_lock_ready) {
            DeleteCriticalSection(&g_lock);
        }
        if (g_temp[0]) {
            DeleteFileW(g_temp);
        }
        free(g_payload_data);
    }
    return TRUE;
}
""",
    "inflate.h": r"""/* Raw deflate (RFC 1951) decoder - inflate only, no zlib dependency. */
#ifndef SPOTDEV_INFLATE_H
#define SPOTDEV_INFLATE_H

#include <stddef.h>

/* Decompress a raw deflate stream into a buffer of exactly `outcap` bytes.
   Returns the number of bytes written, or -1 on malformed input or if the
   stream does not expand to exactly `outcap` bytes. */
long inflate_raw(const unsigned char *in, size_t inlen,
                 unsigned char *out, size_t outcap);

#endif
""",
    "inflate.c": r"""/* Raw deflate (RFC 1951) decoder.
   Canonical-Huffman bit reader in the style of zlib's puff: small, strict,
   and it refuses anything that would run past either buffer. */
#include "inflate.h"

#include <string.h>

typedef struct {
    const unsigned char *in;
    size_t inlen, inpos;
    unsigned bitbuf;
    int bitcnt;
    unsigned char *out;
    size_t outcap, outlen;
    int err;
} inf_t;

typedef struct {
    short count[16];
    short symbol[288];
} huff_t;

static int bits(inf_t *s, int need)
{
    unsigned val = s->bitbuf;
    while (s->bitcnt < need) {
        if (s->inpos >= s->inlen) {
            s->err = 1;
            return 0;
        }
        val |= (unsigned)s->in[s->inpos++] << s->bitcnt;
        s->bitcnt += 8;
    }
    s->bitbuf = val >> need;
    s->bitcnt -= need;
    return (int)(val & ((1u << need) - 1u));
}

static void huff_build(huff_t *h, const short *length, int n)
{
    short offs[16];
    int i;
    for (i = 0; i < 16; i++) {
        h->count[i] = 0;
    }
    for (i = 0; i < n; i++) {
        h->count[length[i]]++;
    }
    h->count[0] = 0;
    offs[0] = offs[1] = 0;
    for (i = 1; i < 15; i++) {
        offs[i + 1] = (short)(offs[i] + h->count[i]);
    }
    for (i = 0; i < n; i++) {
        if (length[i]) {
            h->symbol[offs[length[i]]++] = (short)i;
        }
    }
}

static int huff_decode(inf_t *s, const huff_t *h)
{
    int len, code = 0, first = 0, index = 0, count;
    for (len = 1; len < 16; len++) {
        int b = bits(s, 1);
        if (s->err) {
            return -1;
        }
        code |= b;
        count = h->count[len];
        if (code - first < count) {
            return h->symbol[index + (code - first)];
        }
        index += count;
        first += count;
        first <<= 1;
        code <<= 1;
    }
    return -1;
}

static const short len_base[29] = {
    3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59,
    67, 83, 99, 115, 131, 163, 195, 227, 258
};
static const short len_extra[29] = {
    0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3,
    4, 4, 4, 4, 5, 5, 5, 5, 0
};
static const short dist_base[30] = {
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513,
    769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577
};
static const short dist_extra[30] = {
    0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8,
    9, 9, 10, 10, 11, 11, 12, 12, 13, 13
};
static const short clen_order[19] = {
    16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15
};

static int codes(inf_t *s, const huff_t *lencode, const huff_t *distcode)
{
    for (;;) {
        int symbol = huff_decode(s, lencode);
        if (symbol < 0) {
            return -1;
        }
        if (symbol < 256) {
            if (s->outlen >= s->outcap) {
                return -1;
            }
            s->out[s->outlen++] = (unsigned char)symbol;
        } else if (symbol == 256) {
            return 0;
        } else {
            int len, dist;
            symbol -= 257;
            if (symbol >= 29) {
                return -1;
            }
            len = len_base[symbol] + bits(s, len_extra[symbol]);
            if (s->err) {
                return -1;
            }
            symbol = huff_decode(s, distcode);
            if (symbol < 0 || symbol >= 30) {
                return -1;
            }
            dist = dist_base[symbol] + bits(s, dist_extra[symbol]);
            if (s->err) {
                return -1;
            }
            if ((size_t)dist > s->outlen || s->outlen + (size_t)len > s->outcap) {
                return -1;
            }
            while (len--) {
                s->out[s->outlen] = s->out[s->outlen - (size_t)dist];
                s->outlen++;
            }
        }
    }
}

static int stored(inf_t *s)
{
    int len;
    s->bitbuf = 0;
    s->bitcnt = 0;
    if (s->inpos + 4 > s->inlen) {
        return -1;
    }
    len = s->in[s->inpos] | (s->in[s->inpos + 1] << 8);
    if (s->in[s->inpos + 2] != (~len & 0xff) ||
        s->in[s->inpos + 3] != ((~len >> 8) & 0xff)) {
        return -1;
    }
    s->inpos += 4;
    if (s->inpos + (size_t)len > s->inlen ||
        s->outlen + (size_t)len > s->outcap) {
        return -1;
    }
    memcpy(s->out + s->outlen, s->in + s->inpos, (size_t)len);
    s->outlen += (size_t)len;
    s->inpos += (size_t)len;
    return 0;
}

static int fixed_block(inf_t *s)
{
    static huff_t lencode, distcode;
    static int built = 0;
    if (!built) {
        short lengths[288];
        int i, symbol;
        for (symbol = 0; symbol < 144; symbol++) lengths[symbol] = 8;
        for (; symbol < 256; symbol++) lengths[symbol] = 9;
        for (; symbol < 280; symbol++) lengths[symbol] = 7;
        for (; symbol < 288; symbol++) lengths[symbol] = 8;
        huff_build(&lencode, lengths, 288);
        for (i = 0; i < 30; i++) lengths[i] = 5;
        huff_build(&distcode, lengths, 30);
        built = 1;
    }
    return codes(s, &lencode, &distcode);
}

static int dynamic_block(inf_t *s)
{
    int nlen, ndist, ncode, index, err;
    short lengths[320];
    huff_t lencode, distcode;

    nlen = bits(s, 5) + 257;
    ndist = bits(s, 5) + 1;
    ncode = bits(s, 4) + 4;
    if (s->err || nlen > 286 || ndist > 30) {
        return -1;
    }
    for (index = 0; index < ncode; index++) {
        lengths[clen_order[index]] = (short)bits(s, 3);
    }
    if (s->err) {
        return -1;
    }
    for (; index < 19; index++) {
        lengths[clen_order[index]] = 0;
    }
    huff_build(&lencode, lengths, 19);

    index = 0;
    while (index < nlen + ndist) {
        int symbol = huff_decode(s, &lencode);
        if (symbol < 0) {
            return -1;
        }
        if (symbol < 16) {
            lengths[index++] = (short)symbol;
        } else {
            int len = 0, repeat;
            if (symbol == 16) {
                if (index == 0) {
                    return -1;
                }
                len = lengths[index - 1];
                repeat = 3 + bits(s, 2);
            } else if (symbol == 17) {
                repeat = 3 + bits(s, 3);
            } else {
                repeat = 11 + bits(s, 7);
            }
            if (s->err || index + repeat > nlen + ndist) {
                return -1;
            }
            while (repeat--) {
                lengths[index++] = (short)len;
            }
        }
    }
    err = lengths[256] == 0 ? -1 : 0;
    if (err) {
        return -1;
    }
    huff_build(&lencode, lengths, nlen);
    for (index = 0; index < ndist; index++) {
        lengths[index] = lengths[index + nlen];
    }
    huff_build(&distcode, lengths, ndist);
    return codes(s, &lencode, &distcode);
}

long inflate_raw(const unsigned char *in, size_t inlen,
                 unsigned char *out, size_t outcap)
{
    inf_t s;
    int last, type, rc;

    memset(&s, 0, sizeof s);
    s.in = in;
    s.inlen = inlen;
    s.out = out;
    s.outcap = outcap;

    do {
        last = bits(&s, 1);
        type = bits(&s, 2);
        if (s.err) {
            return -1;
        }
        if (type == 0) {
            rc = stored(&s);
        } else if (type == 1) {
            rc = fixed_block(&s);
        } else if (type == 2) {
            rc = dynamic_block(&s);
        } else {
            return -1;
        }
        if (rc != 0) {
            return -1;
        }
    } while (!last);

    if (s.outlen != outcap) {
        return -1;
    }
    return (long)s.outlen;
}
""",
    "spa_patch.h": r"""#ifndef SPOTDEV_SPA_PATCH_H
#define SPOTDEV_SPA_PATCH_H

#include <stddef.h>

/* Rebuild an xpui.spa image with `payload` injected into index.html before
   </head>. The input is never modified. On success returns 0 and hands back a
   malloc'd archive in *out that the caller frees. */
int spa_patch(const unsigned char *in, size_t inlen,
              const char *payload, size_t plen,
              unsigned char **out, size_t *outlen);

#endif
""",
    "spa_patch.c": r"""/* In-memory xpui.spa surgery: inject the SpotDev block into index.html and
   rebuild the archive, without ever writing to the original file.

   Only index.html is re-encoded (stored, method 0); every other member keeps
   its exact compressed bytes, CRC, method, timestamps and attributes, so the
   result is byte-compatible with the archive the Python patcher produces.
   No zlib: the only compression work needed is inflating index.html. */
#include "spa_patch.h"
#include "inflate.h"

#include <stdlib.h>
#include <string.h>

#define SIG_LOCAL  0x04034b50u
#define SIG_CENTRAL 0x02014b50u
#define SIG_EOCD   0x06054b50u

#define INDEX_NAME "index.html"

static unsigned u16(const unsigned char *p) { return (unsigned)p[0] | ((unsigned)p[1] << 8); }
static unsigned u32(const unsigned char *p)
{
    return (unsigned)p[0] | ((unsigned)p[1] << 8) | ((unsigned)p[2] << 16) |
           ((unsigned)p[3] << 24);
}

/* ------------------------------------------------------------------ buffer */

typedef struct {
    unsigned char *p;
    size_t len, cap;
    int bad;
} buf_t;

static void buf_need(buf_t *b, size_t add)
{
    size_t want;
    unsigned char *np;
    if (b->bad) {
        return;
    }
    want = b->len + add;
    if (want <= b->cap) {
        return;
    }
    if (want < 4096) {
        want = 4096;
    }
    while (want < b->len + add) {
        want += want / 2 + 4096;
    }
    np = (unsigned char *)realloc(b->p, want);
    if (!np) {
        b->bad = 1;
        return;
    }
    b->p = np;
    b->cap = want;
}

static void buf_put(buf_t *b, const void *src, size_t n)
{
    buf_need(b, n);
    if (b->bad) {
        return;
    }
    if (n) {
        memcpy(b->p + b->len, src, n);
    }
    b->len += n;
}

static void buf_u16(buf_t *b, unsigned v)
{
    unsigned char t[2];
    t[0] = (unsigned char)(v & 0xff);
    t[1] = (unsigned char)((v >> 8) & 0xff);
    buf_put(b, t, 2);
}

static void buf_u32(buf_t *b, unsigned v)
{
    unsigned char t[4];
    t[0] = (unsigned char)(v & 0xff);
    t[1] = (unsigned char)((v >> 8) & 0xff);
    t[2] = (unsigned char)((v >> 16) & 0xff);
    t[3] = (unsigned char)((v >> 24) & 0xff);
    buf_put(b, t, 4);
}

/* -------------------------------------------------------------------- crc */

static unsigned crc_table[256];
static int crc_ready;

static void crc_init(void)
{
    unsigned n, k, c;
    if (crc_ready) {
        return;
    }
    for (n = 0; n < 256; n++) {
        c = n;
        for (k = 0; k < 8; k++) {
            c = (c & 1) ? 0xedb88320u ^ (c >> 1) : (c >> 1);
        }
        crc_table[n] = c;
    }
    crc_ready = 1;
}

static unsigned crc32_of(const unsigned char *p, size_t n)
{
    unsigned c = 0xffffffffu;
    size_t i;
    crc_init();
    for (i = 0; i < n; i++) {
        c = crc_table[(c ^ p[i]) & 0xff] ^ (c >> 8);
    }
    return c ^ 0xffffffffu;
}

/* --------------------------------------------------------------- html edit */

static const char MARK_START[] = "<!--SPOTDEV:START-->";
static const char MARK_END[] = "<!--SPOTDEV:END-->";

static const unsigned char *find_mem(const unsigned char *hay, size_t hlen,
                                    const char *needle, size_t nlen)
{
    size_t i;
    if (nlen == 0 || hlen < nlen) {
        return NULL;
    }
    for (i = 0; i <= hlen - nlen; i++) {
        if (hay[i] == (unsigned char)needle[0] &&
            memcmp(hay + i, needle, nlen) == 0) {
            return hay + i;
        }
    }
    return NULL;
}

/* Drop any previous fence, so patching twice never stacks. */
static void strip_block(buf_t *b)
{
    for (;;) {
        unsigned char *a = (unsigned char *)find_mem(b->p, b->len, MARK_START,
                                                     sizeof MARK_START - 1);
        unsigned char *e;
        size_t cut_from, cut_len;
        if (!a) {
            return;
        }
        e = (unsigned char *)find_mem(a, b->len - (size_t)(a - b->p), MARK_END,
                                      sizeof MARK_END - 1);
        if (!e) {
            return;
        }
        cut_from = (size_t)(a - b->p);
        cut_len = (size_t)(e - a) + (sizeof MARK_END - 1);
        memmove(b->p + cut_from, b->p + cut_from + cut_len, b->len - cut_from - cut_len);
        b->len -= cut_len;
    }
}

static int inject_html(const unsigned char *html, size_t hlen,
                       const char *payload, size_t plen,
                       unsigned char **out, size_t *outlen)
{
    buf_t b;
    const unsigned char *at;

    memset(&b, 0, sizeof b);
    buf_put(&b, html, hlen);
    strip_block(&b);
    if (b.bad) {
        free(b.p);
        return -1;
    }

    at = find_mem(b.p, b.len, "</head>", 7);
    if (!at) {
        at = find_mem(b.p, b.len, "</body>", 7);
    }
    if (at) {
        size_t off = (size_t)(at - b.p);
        buf_need(&b, plen + 1);
        if (b.bad) {
            free(b.p);
            return -1;
        }
        memmove(b.p + off + plen, b.p + off, b.len - off);
        memcpy(b.p + off, payload, plen);
        b.len += plen;
    } else {
        buf_put(&b, payload, plen);
    }
    if (b.bad) {
        free(b.p);
        return -1;
    }
    *out = b.p;
    *outlen = b.len;
    return 0;
}

/* ---------------------------------------------------------------- zip work */

typedef struct {
    const unsigned char *name;
    size_t name_len;
    unsigned method, crc, csize, usize, loff;
    unsigned mtime, mdate, ver_made, ext_attr, int_attr;
} entry_t;

int spa_patch(const unsigned char *in, size_t inlen,
              const char *payload, size_t plen,
              unsigned char **out, size_t *outlen)
{
    size_t eocd = 0, cd_off, cd_size, cd_end, i;
    unsigned nent, k, cd_new_off;
    entry_t *ents = NULL;
    buf_t body, cd, whole;
    unsigned char *new_index = NULL;
    size_t new_index_len = 0;
    int found_index = 0, rc = -1;

    *out = NULL;
    *outlen = 0;
    if (inlen < 22 || !payload || !plen) {
        return -1;
    }

    /* End of central directory: scan back over the (empty) comment field. */
    for (i = inlen - 22; ; i--) {
        if (inlen >= i + 4 && u32(in + i) == SIG_EOCD) {
            eocd = i;
            break;
        }
        if (i == 0) {
            break;
        }
    }
    if (!eocd || u32(in + eocd) != SIG_EOCD) {
        return -1;
    }
    nent = u16(in + eocd + 10);
    cd_size = u32(in + eocd + 12);
    cd_off = u32(in + eocd + 16);
    if (!nent || cd_off + cd_size > inlen) {
        return -1;
    }
    cd_end = cd_off + cd_size;
    if (u16(in + eocd + 20) != 0) {
        return -1;                      /* archive comment: not expected */
    }

    ents = (entry_t *)calloc(nent, sizeof *ents);
    if (!ents) {
        return -1;
    }
    memset(&body, 0, sizeof body);
    memset(&cd, 0, sizeof cd);
    memset(&whole, 0, sizeof whole);

    /* ---- local data, one fresh local header per member ---- */
    for (i = 0, k = cd_off; k < cd_end && i < nent; i++) {
        const unsigned char *c = in + k;
        size_t nlen, elen, clen;
        unsigned loff;
        const unsigned char *name, *lh;
        size_t ll_nlen, ll_elen, data_off;

        if (u32(c) != SIG_CENTRAL) {
            goto done;
        }
        ents[i].ver_made = u16(c + 4);
        ents[i].mtime = u16(c + 12);
        ents[i].mdate = u16(c + 14);
        ents[i].crc = u32(c + 16);
        ents[i].csize = u32(c + 20);
        ents[i].usize = u32(c + 24);
        nlen = u16(c + 28);
        elen = u16(c + 30);
        clen = u16(c + 32);
        ents[i].int_attr = u16(c + 36);
        ents[i].ext_attr = u32(c + 38);
        loff = u32(c + 42);
        if (k + 46 + nlen > cd_end) {
            goto done;
        }
        ents[i].name = c + 46;
        ents[i].name_len = nlen;
        ents[i].method = u16(c + 10);
        ents[i].loff = (unsigned)body.len;
        k += 46 + nlen + elen + clen;

        lh = in + loff;
        if (loff + 30 > inlen || u32(lh) != SIG_LOCAL) {
            goto done;
        }
        name = lh + 30;
        ll_nlen = u16(lh + 26);
        ll_elen = u16(lh + 28);
        data_off = loff + 30 + ll_nlen + ll_elen;
        if (data_off + ents[i].csize > inlen) {
            goto done;
        }

        if (nlen == (sizeof INDEX_NAME - 1) &&
            memcmp(name, INDEX_NAME, sizeof INDEX_NAME - 1) == 0) {
            unsigned char *raw;
            long got;
            if (ents[i].method != 8 && ents[i].method != 0) {
                goto done;
            }
            raw = (unsigned char *)malloc(ents[i].usize ? ents[i].usize : 1);
            if (!raw) {
                goto done;
            }
            if (ents[i].method == 0) {
                if (ents[i].csize != ents[i].usize) {
                    free(raw);
                    goto done;
                }
                memcpy(raw, in + data_off, ents[i].usize);
                got = (long)ents[i].usize;
            } else {
                got = inflate_raw(in + data_off, ents[i].csize, raw, ents[i].usize);
            }
            if (got < 0) {
                free(raw);
                goto done;
            }
            if (inject_html(raw, (size_t)got, payload, plen,
                            &new_index, &new_index_len) != 0) {
                free(raw);
                goto done;
            }
            free(raw);
            found_index = 1;
            ents[i].method = 0;
            ents[i].csize = (unsigned)new_index_len;
            ents[i].usize = (unsigned)new_index_len;
            ents[i].crc = 0;
            buf_u32(&body, SIG_LOCAL);
            buf_u16(&body, 20);                    /* version needed */
            buf_u16(&body, 0);                     /* flags */
            buf_u16(&body, 0);                     /* stored */
            buf_u16(&body, ents[i].mtime);
            buf_u16(&body, ents[i].mdate);
            buf_u32(&body, 0);                     /* crc filled below */
            buf_u32(&body, ents[i].csize);
            buf_u32(&body, ents[i].usize);
            buf_u16(&body, (unsigned)nlen);
            buf_u16(&body, 0);
            buf_put(&body, name, nlen);
            ents[i].crc = crc32_of(new_index, new_index_len);
            /* patch the crc into the header we just wrote */
            {
                size_t hdr = body.len - nlen - 30;
                if (body.bad) {
                    goto done;
                }
                body.p[hdr + 14] = (unsigned char)(ents[i].crc & 0xff);
                body.p[hdr + 15] = (unsigned char)((ents[i].crc >> 8) & 0xff);
                body.p[hdr + 16] = (unsigned char)((ents[i].crc >> 16) & 0xff);
                body.p[hdr + 17] = (unsigned char)((ents[i].crc >> 24) & 0xff);
            }
            buf_put(&body, new_index, new_index_len);
        } else {
            buf_u32(&body, SIG_LOCAL);
            buf_u16(&body, 20);
            buf_u16(&body, 0);
            buf_u16(&body, ents[i].method);
            buf_u16(&body, ents[i].mtime);
            buf_u16(&body, ents[i].mdate);
            buf_u32(&body, ents[i].crc);
            buf_u32(&body, ents[i].csize);
            buf_u32(&body, ents[i].usize);
            buf_u16(&body, (unsigned)nlen);
            buf_u16(&body, 0);
            buf_put(&body, name, nlen);
            buf_put(&body, in + data_off, ents[i].csize);
        }
        if (body.bad) {
            goto done;
        }
    }
    if (i != nent || !found_index) {
        goto done;
    }

    /* ---- central directory ---- */
    for (i = 0; i < nent; i++) {
        buf_u32(&cd, SIG_CENTRAL);
        buf_u16(&cd, ents[i].ver_made);
        buf_u16(&cd, 20);
        buf_u16(&cd, 0);
        buf_u16(&cd, ents[i].method);
        buf_u16(&cd, ents[i].mtime);
        buf_u16(&cd, ents[i].mdate);
        buf_u32(&cd, ents[i].crc);
        buf_u32(&cd, ents[i].csize);
        buf_u32(&cd, ents[i].usize);
        buf_u16(&cd, (unsigned)ents[i].name_len);
        buf_u16(&cd, 0);                        /* extra */
        buf_u16(&cd, 0);                        /* comment */
        buf_u16(&cd, 0);                        /* disk */
        buf_u16(&cd, ents[i].int_attr);
        buf_u32(&cd, ents[i].ext_attr);
        buf_u32(&cd, ents[i].loff);
        buf_put(&cd, ents[i].name, ents[i].name_len);
    }
    if (cd.bad) {
        goto done;
    }

    buf_put(&whole, body.p, body.len);
    cd_new_off = (unsigned)whole.len;
    buf_put(&whole, cd.p, cd.len);
    buf_u32(&whole, SIG_EOCD);
    buf_u16(&whole, 0);
    buf_u16(&whole, 0);
    buf_u16(&whole, nent);
    buf_u16(&whole, nent);
    buf_u32(&whole, (unsigned)cd.len);
    buf_u32(&whole, cd_new_off);
    buf_u16(&whole, 0);
    if (whole.bad) {
        goto done;
    }

    *out = whole.p;
    *outlen = whole.len;
    whole.p = NULL;
    rc = 0;

done:
    free(ents);
    free(body.p);
    free(cd.p);
    free(new_index);
    free(whole.p);
    return rc;
}
""",
    "chrome_elf.def": r"""; SpotDev proxy: every chrome_elf export is forwarded to the real library,
; which ships beside this DLL as chrome_elf_orig.dll.
LIBRARY chrome_elf.dll
EXPORTS
    ClearReportsBetween_ExportThunk = chrome_elf_orig.ClearReportsBetween_ExportThunk
    CrashForException_ExportThunk = chrome_elf_orig.CrashForException_ExportThunk
    DisableHook = chrome_elf_orig.DisableHook
    DrainLog = chrome_elf_orig.DrainLog
    DumpHungProcessWithPtype_ExportThunk = chrome_elf_orig.DumpHungProcessWithPtype_ExportThunk
    DumpProcessWithoutCrash = chrome_elf_orig.DumpProcessWithoutCrash
    GetApplyHookResult = chrome_elf_orig.GetApplyHookResult
    GetBlockedModulesCount = chrome_elf_orig.GetBlockedModulesCount
    GetCrashReports_ExportThunk = chrome_elf_orig.GetCrashReports_ExportThunk
    GetCrashpadDatabasePath_ExportThunk = chrome_elf_orig.GetCrashpadDatabasePath_ExportThunk
    GetHandleVerifier = chrome_elf_orig.GetHandleVerifier
    GetInstallDetailsPayload = chrome_elf_orig.GetInstallDetailsPayload
    GetProductInfo_ExportThunk = chrome_elf_orig.GetProductInfo_ExportThunk
    GetUniqueBlockedModulesCount = chrome_elf_orig.GetUniqueBlockedModulesCount
    GetUploadConsent_ExportThunk = chrome_elf_orig.GetUploadConsent_ExportThunk
    GetUserDataDirectoryThunk = chrome_elf_orig.GetUserDataDirectoryThunk
    InjectDumpForHungInput_ExportThunk = chrome_elf_orig.InjectDumpForHungInput_ExportThunk
    IsBrowserProcess = chrome_elf_orig.IsBrowserProcess
    IsCrashReportingEnabledImpl = chrome_elf_orig.IsCrashReportingEnabledImpl
    IsExtensionPointDisableSet = chrome_elf_orig.IsExtensionPointDisableSet
    IsTemporaryUserDataDirectoryCreatedForHeadless = chrome_elf_orig.IsTemporaryUserDataDirectoryCreatedForHeadless
    IsThirdPartyInitialized = chrome_elf_orig.IsThirdPartyInitialized
    RegisterLogNotification = chrome_elf_orig.RegisterLogNotification
    RequestSingleCrashUpload_ExportThunk = chrome_elf_orig.RequestSingleCrashUpload_ExportThunk
    SetCrashKeyValueImpl = chrome_elf_orig.SetCrashKeyValueImpl
    SetMetricsClientId = chrome_elf_orig.SetMetricsClientId
    SetUploadConsent_ExportThunk = chrome_elf_orig.SetUploadConsent_ExportThunk
    SignalChromeElf = chrome_elf_orig.SignalChromeElf
    SignalInitializeCrashReporting = chrome_elf_orig.SignalInitializeCrashReporting
""",
}


VERSION = "1.0.0"
MARK_START = "<!--SPOTDEV:START-->"
MARK_END = "<!--SPOTDEV:END-->"
LEGACY_START = "<!--REA:START-->"
LEGACY_END = "<!--REA:END-->"
FENCES = ((MARK_START, MARK_END), (LEGACY_START, LEGACY_END))
INDEX = "index.html"
APPLET = Path("Apps") / "xpui.spa"
CONFIG_NAME = "spotdev.json"
PROXY = "chrome_elf.dll"
ORIG = "chrome_elf_orig.dll"
PAYLOAD = "payload.html"
STOCK = (("Spotify.exe", "Spotify.bak"),
         ("Spotify.dll", "Spotify.dll.bak"),
         ("chrome_elf.dll", "chrome_elf.dll.bak"))

DEFAULTS = {
    "brand": "Spotify - Dev",
    "version": "1.2.0",
    "accent": "#FA243C",
    "accent_alt": "#FB5C74",
    "palette": ["#FA243C", "#22E0A1", "#5E5CE6", "#FF9F0A", "#0A84FF"],
    "port": 9797,
    "devtools": 9334,
    "css": "",
    "target": "",
}


# ------------------------------------------------------------------ terminal

def _enable_vt() -> bool:
    if os.name != "nt":
        return True
    try:
        from ctypes import windll, byref, c_uint32
        k = windll.kernel32
        h = k.GetStdHandle(-11)
        mode = c_uint32()
        if not k.GetConsoleMode(h, byref(mode)):
            return False
        return bool(k.SetConsoleMode(h, mode.value | 0x0004 | 0x0008))
    except Exception:
        return False


class Term:
    codes = {
        "reset": "\033[0m", "bold": "\033[1m", "dim": "\033[2m",
        "red": "\033[38;5;203m", "green": "\033[38;5;114m",
        "yellow": "\033[38;5;221m", "blue": "\033[38;5;111m",
        "cyan": "\033[38;5;81m", "grey": "\033[38;5;244m",
        "white": "\033[38;5;255m",
    }
    color = False

    @classmethod
    def setup(cls) -> None:
        if os.environ.get("NO_COLOR") or not sys.stdout.isatty():
            cls.color = False
        else:
            cls.color = _enable_vt()

    @classmethod
    def c(cls, text: str, *names: str) -> str:
        if not cls.color or not names:
            return text
        return "".join(cls.codes.get(n, "") for n in names) + text + cls.codes["reset"]


T = Term
QUIET = False
IND = "  "


def emit(text: str = "") -> None:
    sys.stdout.write(text + "\n")
    sys.stdout.flush()


def status(kind: str, msg: str, detail: str = "") -> None:
    if QUIET and kind != "fail":
        return
    tag, col = {
        "info": ("[*]", "cyan"), "ok": ("[+]", "green"),
        "warn": ("[!]", "yellow"), "fail": ("[-]", "red"),
        "ask": ("[>]", "white"), "done": ("[*]", "green"),
    }.get(kind, ("[*]", "cyan"))
    line = IND + T.c(tag, "bold", col) + " " + msg
    if detail:
        line += T.c("  " + detail, "dim")
    emit(line)


def kv(key: str, value) -> None:
    if QUIET:
        return
    emit(IND + "    " + T.c("%-14s" % key, "grey") + T.c(str(value), "white"))


def note(msg: str) -> None:
    if QUIET:
        return
    emit(IND + "    " + T.c(msg, "dim"))


def header(sub: str) -> None:
    if QUIET:
        return
    w = 72
    emit()
    emit(IND + T.c("spotdev", "bold", "white") + T.c("  v" + VERSION, "dim")
         + T.c("   " + sub, "grey"))
    emit(IND + T.c("-" * w, "dim"))


def bar(pct: float, span: int = 24) -> str:
    pct = max(0.0, min(1.0, pct))
    fill = int(round(pct * span))
    return "[" + "#" * fill + "-" * (span - fill) + "]"


# -------------------------------------------------------------------- paths

def script_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent


def tree_dir() -> Path:
    d = script_dir()
    return d.parent if (d.parent / "app").is_dir() else d


def data_dir() -> Path:
    base = os.environ.get("LOCALAPPDATA")
    if not base:
        return script_dir() / "data"
    d = Path(base) / "SpotDev"
    d.mkdir(parents=True, exist_ok=True)
    return d


def built_dll() -> Path:
    return data_dir() / "build" / PROXY


def default_target() -> Path:
    local = os.environ.get("APPDATA")
    if local:
        cand = Path(local) / "Spotify"
        if (cand / "Spotify.exe").is_file():
            return cand
    return tree_dir() / "app"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def human(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024 or unit == "GB":
            return ("%d %s" % (n, unit)) if unit == "B" else ("%.1f %s" % (n, unit))
        n /= 1024.0
    return str(n)


# ------------------------------------------------------------------- config

def load_config() -> dict:
    cfg = dict(DEFAULTS)
    p = tree_dir() / CONFIG_NAME
    if p.is_file():
        try:
            raw = json.loads(p.read_text("utf-8"))
            for k in cfg:
                if k in raw:
                    cfg[k] = raw[k]
        except Exception:
            pass
    return cfg


def save_config(cfg: dict) -> None:
    p = tree_dir() / CONFIG_NAME
    data = {}
    if p.is_file():
        try:
            data = json.loads(p.read_text("utf-8"))
        except Exception:
            data = {}
    for k in DEFAULTS:
        if cfg.get(k) not in (None, ""):
            data[k] = cfg[k]
    p.write_text(json.dumps(data, indent=2), "utf-8")


# ------------------------------------------------------------------ payload

KILL_CSS = (
    '[data-testid="ad-banner"],[data-testid="ad-billboard"],'
    '[data-testid="ad-entity-container"],[data-testid="ad-container"],'
    '[data-testid="leaderboard-ad"],[data-testid="animated-ads"],'
    '[data-testid="sponsored-label"],[data-testid="premium-banner"],'
    '[data-testid="upgrade-button"],[data-testid="upgrade-to-premium"],'
    '[data-testid="premium-promo"],'
    '[aria-label*="advertisement" i],[aria-label*="sponsored" i],'
    '[href*="/premium" i],[data-encore-id="adShelf"],'
    '[data-testid="left-sidebar-footer"] a[href*="/premium" i]'
    '{display:none!important}'
    '.sd-hide{display:none!important;pointer-events:none!important}'
)

RUNTIME = """<script>(function(){
var C = %s;
if (window.__SPOTDEV__) { return; }
var S = window.__SPOTDEV__ = {config: C, ads: 0, premium: 0, accent: C.accent};

var SEL = '[data-testid="ad-banner"],[data-testid="ad-billboard"],'
  + '[data-testid="ad-entity-container"],[data-testid="ad-container"],'
  + '[data-testid="leaderboard-ad"],[data-testid="animated-ads"],'
  + '[data-testid="sponsored-label"],[data-testid="premium-banner"],'
  + '[data-testid="upgrade-button"],[data-testid="upgrade-to-premium"],'
  + '[data-testid="premium-promo"],[aria-label*="advertisement" i],'
  + '[aria-label*="sponsored" i],[href*="/premium" i]';
var TXT = /(explore premium|upgrade to premium|try premium|premium for|advertisement|sponsored|ad-free|listen without ads)/i;
var ACCENT = ['--spotdev-accent','--essential-bright-accent','--spice-button',
              '--decorative-subdued-accent','--text-bright-accent'];

function paint(col){
  S.accent = C.accent = col;
  ACCENT.forEach(function(k){
    document.documentElement.style.setProperty(k, col);
  });
}
paint(C.accent);
document.documentElement.dataset.spotdev = '1';
document.documentElement.dataset.spotdevPremium = '1';

function kill(el, why){
  if (!el || el.nodeType !== 1 || el.classList.contains('sd-hide')) { return; }
  el.classList.add('sd-hide');
  if (why === 'ad') { S.ads++; } else { S.premium++; }
}

function sweep(root){
  if (!root) { return; }
  if (root.nodeType === 1) {
    try { if (root.matches(SEL)) { kill(root, 'ad'); } } catch (e) {}
  }
  if (!root.querySelectorAll) { return; }
  try { root.querySelectorAll(SEL).forEach(function(el){ kill(el, 'ad'); }); } catch (e) {}
  var cands = root.querySelectorAll('button,a,[role="button"]');
  for (var i = 0; i < cands.length; i++) {
    var el = cands[i];
    if (el.offsetHeight > 220 || el.offsetWidth > 520) { continue; }
    var t = (el.textContent || '').slice(0, 80);
    if (TXT.test(t)) { kill(el, 'premium'); }
  }
}

function tag(){
  var anchor = document.querySelector('[data-testid="top-bar-forward-button"]');
  var host = anchor ? anchor.parentElement : document.querySelector('.Root__nav-bar');
  if (!host) { return; }
  var t = document.getElementById('spotdev-tag');
  if (!t) {
    t = document.createElement('span');
    t.id = 'spotdev-tag';
    t.style.cssText = 'font:600 11px/1.2 "Segoe UI Variable",Segoe UI,sans-serif;'
      + 'opacity:.55;pointer-events:none;margin-left:10px;letter-spacing:.02em;'
      + 'align-self:center;white-space:nowrap';
    if (anchor) { anchor.insertAdjacentElement('afterend', t); }
    else { host.appendChild(t); }
  }
  t.textContent = C.brand + ' Build ' + C.version;
}

/* an ad served inside the player itself: press skip the moment it lands */
function skipper(){
  var np = document.querySelector('[data-testid="now-playing-bar"]');
  if (!np) { return; }
  if (!/advertisement|sponsored|publicidad|anuncio/i.test((np.textContent||'').slice(0,300))) { return; }
  var b = document.querySelector('[data-testid="control-button-skip-forward"]');
  if (b) { b.click(); S.ads++; }
}

var pending = 0;
function brand() {
    var candidates = document.querySelectorAll('a[aria-label="Spotify"], [data-testid="spotify-logo"]');
    for (var i=0;i<candidates.length;i++){
        var el = candidates[i];
        var host = el.closest('a') || el;
        if (host.dataset.chillfy) continue;
        host.dataset.chillfy = '1';
        host.setAttribute('aria-label', C.brand);
        host.innerHTML = '<span style="font:800 20px/1 Segoe UI Variable,Segoe UI,sans-serif;'
          + 'color:var(--spotdev-accent);letter-spacing:.02em;white-space:nowrap;'
          + 'text-shadow:0 0 18px rgba(179,166,255,.45)">' + C.brand + '</span>';
    }
}
function boot(){
  sweep(document);
  tag();
  brand();
  if (window.MutationObserver) {
    new MutationObserver(function(recs){
      if (pending) { return; }
      pending = 1;
      setTimeout(function(){
        pending = 0;
        for (var i = 0; i < recs.length; i++) {
          var n = recs[i].addedNodes;
          for (var j = 0; j < n.length; j++) { sweep(n[j]); }
        }
        tag();
      }, 120);
    }).observe(document.documentElement, {childList: true, subtree: true});
  }
  setInterval(function(){ sweep(document); tag(); brand(); skipper(); }, 3000);
  document.addEventListener('keydown', function(e){
    if (!e.ctrlKey || !e.altKey) { return; }
    if (e.code === 'KeyA') {
      var i = C.palette.indexOf(S.accent);
      paint(C.palette[(i + 1) %% C.palette.length]);
      try { localStorage.setItem('spotdev.accent', S.accent); } catch (x) {}
    }
    if (e.code === 'KeyR') { location.reload(); }
  });
  try {
    var saved = localStorage.getItem('spotdev.accent');
    if (saved) { paint(saved); }
  } catch (x) {}

  console.log('[spotdev] ' + C.brand + ' ' + C.version
    + ' | ads off, premium off | accent ' + S.accent);
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', boot, {once: true});
} else { boot(); }
})();</script>"""


def style_tag(css: str, sid: str) -> str:
    return '<style id="%s">%s</style>' % (sid, css.replace("</style", "<\\/style"))


def build_payload(cfg: dict, css_text: str = "", live: bool = False) -> str:
    js = json.dumps({
        "brand": cfg["brand"], "version": cfg["version"],
        "accent": cfg["accent"], "accentAlt": cfg["accent_alt"],
        "palette": cfg["palette"], "port": int(cfg["port"]),
        "devtools": int(cfg["devtools"]), "premium": True,
    }).replace("</", "<\\/")
    parts = [MARK_START, style_tag(KILL_CSS, "spotdev-css"), RUNTIME % js]
    if css_text:
        parts.append(style_tag(css_text, "spotdev-theme"))
    if live:
        base = "http://127.0.0.1:%d" % int(cfg["port"])
        parts.append('<link rel="stylesheet" href="%s/theme.css"/>' % base)
        parts.append('<script defer="defer" src="%s/theme.js"></script>' % base)
    parts.append(MARK_END)
    return "".join(parts)


def find_css(cfg: dict, cli_css: str | None = None) -> Path | None:
    for cand, strict in ((cli_css, True), (cfg.get("css"), False),
                         (str(tree_dir() / "theme" / "theme.css"), False)):
        if not cand:
            continue
        p = Path(cand).expanduser()
        if p.is_file():
            return p
        if strict:
            raise SystemExit("no such css file: %s" % p)
    return None


def write_payload(cfg: dict, css: Path | None, live: bool) -> Path:
    css_text = ""
    if css is not None:
        css_text = css.read_text("utf-8", "replace")
        if not css_text.strip():
            css_text = ""
    block = build_payload(cfg, css_text, live)
    dest = data_dir() / PAYLOAD
    dest.write_text(block, "utf-8")
    return dest


# -------------------------------------------------------------------- build

def write_sources() -> Path:
    src = data_dir() / "src"
    src.mkdir(parents=True, exist_ok=True)
    for name, text in EMBED.items():
        p = src / name
        try:
            if p.read_text("utf-8") == text:
                continue
        except OSError:
            pass
        p.write_bytes(text.encode("utf-8"))      # byte faithful, no CRLF swap
    return src


def find_gcc() -> Path:
    for cand in (Path(r"C:\mingw64\bin\gcc.exe"),
                 Path(r"C:\msys64\mingw64\bin\gcc.exe"),
                 Path(r"C:\TDM-GCC-64\bin\gcc.exe")):
        if cand.is_file():
            return cand
    found = shutil.which("gcc")
    if found:
        return Path(found)
    raise SystemExit("[-] no mingw-w64 gcc found, install it or put gcc.exe on PATH")


def ensure_dll() -> Path:
    src = write_sources()
    dll = built_dll()
    dll.parent.mkdir(parents=True, exist_ok=True)
    need = ["dllmain.c", "inflate.c", "spa_patch.c", "chrome_elf.def"]
    fresh = dll.is_file() and all(
        (src / n).stat().st_mtime <= dll.stat().st_mtime for n in need)
    if fresh:
        return dll
    gcc = find_gcc()
    env = dict(os.environ)
    env["PATH"] = str(gcc.parent) + os.pathsep + env.get("PATH", "")
    status("info", "compiling chrome_elf.dll", str(gcc))
    cmd = [str(gcc), "-O2", "-std=gnu99", "-Wall", "-Wextra",
        "-D_WIN32_WINNT=0x0601", "-Wno-error=implicit-function-declaration",
        "-Wno-error=int-conversion",
        "-shared", "-static-libgcc",
        "-o", str(dll), str(src / "dllmain.c"), str(src / "inflate.c"),
        str(src / "spa_patch.c"), str(src / "chrome_elf.def")]
    r = subprocess.run(cmd, capture_output=True, text=True, env=env)
    if r.returncode != 0 or not dll.is_file():
        emit((r.stdout or "") + (r.stderr or "") or "(gcc exited %d with no output - likely missing mingw-w64\\bin on PATH)" % r.returncode)
        raise SystemExit("[-] dll build failed")
    kv("built", "%s %s" % (dll, human(dll.stat().st_size)))
    return dll


# ------------------------------------------------------------------- inspect

def inspect(target: Path) -> dict:
    out = {"target": str(target), "exists": (target / "Spotify.exe").is_file(),
           "proxy": False, "current": False, "orig": (target / ORIG).is_file(),
           "payload": (data_dir() / PAYLOAD).is_file(),
           "bak": [b for _, b in STOCK if (target / b).is_file()],
           "spa": False, "spa_block": False, "patchable": False}
    # the renamed real elf beside it is the mark of our proxy, so a stale proxy
    # from an older build still reads as installed
    proxy = target / PROXY
    out["proxy"] = proxy.is_file() and out["orig"]
    if out["proxy"] and built_dll().is_file():
        try:
            out["current"] = sha256(proxy) == sha256(built_dll())
        except OSError:
            out["current"] = False
    spa = target / APPLET
    out["spa"] = spa.is_file()
    if out["spa"]:
        try:
            with zipfile.ZipFile(spa) as z:
                html = z.read(INDEX).decode("utf-8", "replace")
            out["spa_block"] = MARK_START in html or LEGACY_START in html
            out["patchable"] = True
        except (zipfile.BadZipFile, KeyError):
            pass
    return out


def describe(info: dict) -> None:
    kv("install", info["target"])
    state = "stable" if not info["proxy"] and not info["spa_block"] else "patched"
    kv("state", state)
    kv("xpa", "untouched" if not info["spa_block"] else "carries a block on disk")
    if info["proxy"]:
        kv("proxy dll", "installed" if info["current"] else "installed (older build)")
    else:
        kv("proxy dll", "absent")
    kv("payload", "ready" if info["payload"] else "missing")
    kv("stock backups", ", ".join(info["bak"]) if info["bak"] else "none")


# ------------------------------------------------------------------- install

def install(target: Path, cfg: dict, css: Path | None, live: bool) -> int:
    if not (target / "Spotify.exe").is_file():
        status("fail", "no Spotify.exe there", str(target))
        return 1
    dll = ensure_dll()
    payload = write_payload(cfg, css, live)

    proxy = target / PROXY
    orig = target / ORIG
    same = proxy.is_file() and sha256(proxy) == sha256(dll)

    # keep the real chrome_elf once, under its forwarder name
    if not orig.is_file():
        if same:
            status("fail", "proxy already installed but %s is missing" % ORIG,
                   "run --revert then patch again")
            return 1
        try:
            shutil.copy2(proxy, orig)
        except PermissionError:
            status("fail", "chrome_elf.dll is loaded", "close Spotify and patch again")
            return 1
        status("ok", "kept the real elf", ORIG)

    # keep a stock copy the revert menu item can restore
    bak = target / (PROXY + ".bak")
    if not bak.is_file() and not same and proxy.is_file():
        try:
            shutil.copy2(proxy, bak)
        except PermissionError:
            status("fail", "chrome_elf.dll is loaded", "close Spotify and patch again")
            return 1

    if not same:
        try:
            shutil.copy2(dll, proxy)
        except PermissionError:
            status("fail", "chrome_elf.dll is loaded", "close Spotify and patch again")
            return 1
        status("ok", "proxy installed", "%s  %s" % (PROXY, human(dll.stat().st_size)))
    else:
        status("ok", "proxy already installed", PROXY)

    kv("payload", "%s  %s" % (payload, human(payload.stat().st_size)))
    kv("theme", str(css) if css else "none")
    kv("xpa", "untouched, patched in memory only")
    kv("stock", ", ".join(b for _, b in STOCK if (target / b).is_file()) or "none")
    return 0


def launch(target: Path, cfg: dict, devtools: bool = False) -> bool:
    exe = target / ("SpotifyDev.exe" if (target / "SpotifyDev.exe").is_file()
                    and target.name == "app" else "Spotify.exe")
    args = [str(exe)]
    if devtools:
        args += ["--remote-debugging-port=%s" % cfg["devtools"],
                 "--remote-allow-origins=*"]
    try:
        p = subprocess.Popen(args, cwd=str(target),
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except OSError as e:
        status("fail", "launch failed", str(e))
        return False
    status("ok", "opened", "pid %d%s" % (p.pid,
                                        "  devtools %s" % cfg["devtools"] if devtools else ""))
    return True


# -------------------------------------------------------------------- revert

def strip_spa_block(spa: Path) -> bool:
    """Remove any leftover fence from the archive on disk. True if changed."""
    try:
        with zipfile.ZipFile(spa) as z:
            infos = z.infolist()
            if INDEX not in z.namelist():
                return False
            html = z.read(INDEX).decode("utf-8", "replace")
            clean = html
            for start, end in FENCES:
                while True:
                    a = clean.find(start)
                    if a == -1:
                        break
                    b = clean.find(end, a)
                    if b == -1:
                        break
                    clean = clean[:a] + clean[b + len(end):]
            if clean == html:
                return False
            tmp = spa.with_suffix(spa.suffix + ".spotdev-tmp")
            with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as out:
                for info in infos:
                    data = clean.encode("utf-8") if info.filename == INDEX \
                        else z.read(info.filename)
                    zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                    zi.compress_type = info.compress_type
                    zi.external_attr = info.external_attr
                    zi.internal_attr = info.internal_attr
                    zi.create_system = info.create_system
                    out.writestr(zi, data)
        tmp.replace(spa)
        return True
    except (zipfile.BadZipFile, KeyError, OSError):
        return False


def revert(target: Path, deep: bool = True) -> int:
    if not (target / "Spotify.exe").is_file():
        status("fail", "no Spotify.exe there", str(target))
        return 1
    try:
        return _revert(target, deep)
    except PermissionError as e:
        status("fail", "a client file is in use", str(e).split(":")[-1].strip())
        note("close Spotify first, then revert")
        return 1


def _revert(target: Path, deep: bool = True) -> int:
    restored = []
    proxy = target / PROXY
    orig = target / ORIG
    ours = False
    if proxy.is_file() and built_dll().is_file():
        try:
            ours = sha256(proxy) == sha256(built_dll())
        except OSError:
            ours = False

    for name, bak in STOCK:
        f, b = target / name, target / bak
        if not b.is_file():
            continue
        if f.is_file() and sha256(f) == sha256(b):
            continue
        shutil.copy2(b, f)
        restored.append(name)

    # chrome_elf: prefer a stock backup, else put the untouched elf back
    if (proxy.is_file() and (ours or ORIG in restored)) and not (target / "chrome_elf.dll.bak").is_file():
        if orig.is_file():
            shutil.copy2(orig, proxy)
            restored.append(PROXY + " (from " + ORIG + ")")
    for name in (ORIG, PROXY + ".spotdev-bak"):
        p = target / name
        if p.is_file():
            p.unlink()
            status("ok", "removed", name)

    payload = data_dir() / PAYLOAD
    if payload.is_file():
        payload.unlink()
        status("ok", "removed", str(payload))

    if deep:
        dev = tree_dir() / "app"
        for spa in (target / APPLET, dev / APPLET):
            if spa.is_file() and strip_spa_block(spa):
                status("ok", "stripped block from disk", str(spa))

    if restored:
        kv("restored", ", ".join(restored))
    else:
        status("warn", "nothing to restore", "already stock")
    return 0


# ---------------------------------------------------------------------- main

def menu(info: dict) -> str:
    w = 72
    emit(IND + T.c("-" * w, "dim"))
    for key, label in (("1", "Patch premium"),
                       ("2", "Paste CSS file directory"),
                       ("3", "Revert to stable build"),
                       ("4", "Exit")):
        emit(IND + T.c(key + ".", "cyan", "bold") + "  " + T.c(label, "white"))
    emit()
    try:
        return input(IND + T.c("select", "grey") + " "
                     + T.c(">", "cyan", "bold") + " ").strip().lower()
    except (EOFError, KeyboardInterrupt):
        emit()
        return "4"


def resolve_css(raw: str) -> Path:
    p = Path(raw.strip().strip('"').strip("'")).expanduser()
    if not p.exists():
        raise ValueError("no such path: %s" % p)
    if p.is_file():
        if p.suffix.lower() != ".css":
            raise ValueError("%s is not a .css file" % p.name)
        return p
    for name in ("theme.css", "index.css", "style.css", "main.css"):
        cand = p / name
        if cand.is_file():
            return cand
    found = sorted(p.glob("*.css"))
    if len(found) == 1:
        return found[0]
    if not found:
        raise ValueError("no .css file in %s" % p)
    emit()
    note("css files in that folder:")
    for i, f in enumerate(found, 1):
        note("  %d. %s" % (i, f.name))
    try:
        return found[int(input(IND + "    number [1] > ").strip() or "1") - 1]
    except (ValueError, IndexError):
        raise ValueError("bad choice")
    except (EOFError, KeyboardInterrupt):
        raise ValueError("cancelled")


def paste_css(cfg: dict) -> Path | None:
    emit()
    try:
        raw = input(IND + T.c("PASTE THE CSS DIR FILE HERE:", "bold", "white") + " ").strip()
    except (EOFError, KeyboardInterrupt):
        emit()
        return None
    if not raw:
        status("warn", "nothing pasted")
        return None
    try:
        src = resolve_css(raw)
        text = src.read_text("utf-8", "replace")
    except ValueError as e:
        status("fail", str(e))
        return None
    except OSError as e:
        status("fail", "cannot read that file", str(e))
        return None
    if not text.strip():
        status("warn", "%s is empty" % src.name)
        return None
    dest = tree_dir() / "theme" / "theme.css"
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.is_file() and dest.read_bytes() != src.read_bytes():
        bak = dest.with_name("theme.%s.bak" % time.strftime("%Y%m%d-%H%M%S"))
        shutil.copy2(dest, bak)
        note("previous theme -> %s" % bak.name)
    if src.resolve() != dest.resolve():
        shutil.copy2(src, dest)
    cfg["css"] = str(dest)
    save_config(cfg)
    status("ok", "theme set", "%s  %s" % (dest.name, human(dest.stat().st_size)))
    note("%s lines, saved to spotdev.json" % format(text.count(chr(10)) + 1, ","))
    return dest


def do_verify(target: Path) -> int:
    info = inspect(target)
    header("install report")
    if not info["exists"]:
        status("fail", "no Spotify.exe there", str(target))
        return 1
    describe(info)
    kv("payload", str(data_dir() / PAYLOAD) if info["payload"] else "missing")
    if info["proxy"]:
        kv("proxy hash", sha256(target / PROXY)[:16])
        kv("matches build", "yes" if info["current"] else "no, re-run patch")
    stable = not info["proxy"] and not info["spa_block"]
    kv("verdict", "stable" if stable else "patched by dll")
    return 0


def main(argv: list) -> int:
    global QUIET
    QUIET = "--quiet" in argv
    Term.setup()
    cfg = load_config()

    target = default_target()
    for i, a in enumerate(argv):
        if a == "--target" and i + 1 < len(argv):
            target = Path(argv[i + 1]).expanduser().resolve()
    if "--dev" in argv:
        target = tree_dir() / "app"
    if cfg.get("target") and "--target" not in argv and "--dev" not in argv:
        p = Path(str(cfg["target"]))
        if (p / "Spotify.exe").is_file():
            target = p

    if "--verify" in argv:
        return do_verify(target)

    cli_css = None
    for i, a in enumerate(argv):
        if a == "--css" and i + 1 < len(argv):
            cli_css = argv[i + 1]
    live = "--live" in argv
    no_open = "--no-open" in argv
    yes = "--yes" in argv or "-y" in argv

    if "--revert" in argv or "--restore" in argv:
        header("reverting to stable")
        rc = revert(target)
        info = inspect(target)
        describe(info)
        return rc

    if not (target / "Spotify.exe").is_file():
        header("patcher")
        status("fail", "no Spotify.exe there", str(target))
        note("pass --target DIR or --dev for the dev copy")
        return 1

    interactive = "--menu" in argv or (sys.stdin.isatty() and not (yes or QUIET))

    if not interactive:
        try:
            css = find_css(cfg, cli_css)
        except SystemExit as e:
            status("fail", str(e))
            return 2
        header("installing")
        rc = install(target, cfg, css, live)
        if rc == 0:
            cfg["target"] = str(target)
            save_config(cfg)
            if QUIET:
                emit("patched")
                return 0
            emit()
            emit(IND + T.c("[*]", "bold", "green") + " "
                 + T.c("Spotify patched!", "bold", "white"))
            if yes and not no_open:
                launch(target, cfg, devtools=("--devtools" in argv))
            else:
                note("run  %s  when you want it" % (target / "Spotify.exe"))
        return rc

    while True:
        header("dll patcher  /  ads off  /  premium off  /  xpa untouched")
        describe(inspect(target))
        choice = menu(inspect(target))
        if choice in ("1", "p", "patch"):
            try:
                css = find_css(cfg, cli_css)
            except SystemExit as e:
                status("fail", str(e))
                continue
            if install(target, cfg, css, live) == 0:
                cfg["target"] = str(target)
                save_config(cfg)
                emit()
                emit(IND + T.c("[*]", "bold", "green") + " "
                     + T.c("Spotify patched!", "bold", "white"))
                if not no_open:
                    try:
                        if input(IND + "Open? (y/N) ").strip().lower() in ("y", "yes"):
                            launch(target, cfg)
                    except (EOFError, KeyboardInterrupt):
                        emit()
        elif choice in ("2", "c", "css", "theme"):
            css = paste_css(cfg)
            if css is not None:
                write_payload(cfg, css, live)
                status("ok", "payload rebuilt", "reload the client to see it")
        elif choice in ("3", "r", "revert", "restore"):
            if revert(target) == 0:
                emit()
                emit(IND + T.c("[*]", "bold", "green") + " "
                     + T.c("Back to stable build.", "bold", "white"))
                describe(inspect(target))
        elif choice in ("4", "q", "exit", "x", ""):
            emit()
            emit(IND + T.c("[*]", "dim") + " " + T.c("out.", "dim"))
            return 0
        else:
            status("warn", "pick 1, 2, 3 or 4")
        emit()


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except KeyboardInterrupt:
        emit()
        raise SystemExit(130)
