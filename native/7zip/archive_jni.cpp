// One synchronous 7-Zip session per call. No native handle or JNI reference
// outlives the caller. The Kotlin side owns all file handles and cache files.
#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <string>
#include <vector>
#include "Common/MyCom.h"
#include "Windows/PropVariant.h"
#include "7zip/Archive/IArchive.h"
#include "7zip/IPassword.h"

STDAPI CreateObject(const GUID *, const GUID *, void **);

namespace {
using NWindows::NCOM::CPropVariant;
constexpr int ZIP = 1, BZIP2 = 2, SEVEN_Z = 7, XZ = 0xC, TAR = 0xEE, GZIP = 0xEF;
constexpr UInt64 WINDOWS_EPOCH_MS = 11644473600000ULL;
constexpr UInt32 CHUNK = 256 * 1024;

// ZIP and TAR convert code points to UTF-8. The 7z handler instead stores
// one UTF-16 unit per wchar_t for both names and passwords, even on Android.
std::wstring wide(JNIEnv *env, jstring s, bool utf16 = false) {
    if (!s) return {};
    const auto n = env->GetStringLength(s);
    std::vector<jchar> units(n);
    if (n) env->GetStringRegion(s, 0, n, units.data());
    std::wstring result;
    for (int i = 0; i < n; ++i) {
        unsigned c = units[i];
        if (!utf16 && c >= 0xd800 && c < 0xdc00 && i + 1 < n && (units[i+1] & 0xfc00) == 0xdc00)
            c = 0x10000 + ((c - 0xd800) << 10) + (units[++i] & 1023);
        result.push_back(c);
    }
    return result;
}

jstring javaString(JNIEnv *env, const std::wstring &value) {
    std::vector<jchar> units;
    for (unsigned c : value) {
        if (c > 0x10ffff) c = 0xfffd;
        if (c > 0xffff) {
            c -= 0x10000;
            units.push_back(0xd800 + (c >> 10));
            c = 0xdc00 + (c & 1023);
        }
        units.push_back(c);
    }
    return env->NewString(units.data(), units.size());
}

struct Session {
    JNIEnv *env;
    jobject peer;
    int format;
    std::wstring password;
    std::wstring fallbackName;
    bool asked = false;
    jclass type = env->GetObjectClass(peer);
    jmethodID read = env->GetMethodID(type, "read", "(IJI)[B");
    jmethodID write = env->GetMethodID(type, "write", "(J[B)V");
    jmethodID resize = env->GetMethodID(type, "resize", "(J)V");
    jmethodID record = env->GetMethodID(type, "record", "(Ljava/lang/String;ZJJZ)V");

    HRESULT getPassword(BSTR *out) {
        asked = true;
        if (password.empty()) return E_ABORT;
        *out = SysAllocString(password.c_str());
        return *out ? S_OK : E_OUTOFMEMORY;
    }
};

HRESULT seek(Int64 &pos, Int64 length, Int64 delta, UInt32 origin, UInt64 *result) {
    if (origin > STREAM_SEEK_END) return E_INVALIDARG;
    const Int64 base = origin == STREAM_SEEK_SET ? 0 : origin == STREAM_SEEK_CUR ? pos : length;
    if (delta < -base || delta > INT64_MAX - base) return E_INVALIDARG;
    pos = base + delta;
    if (result) *result = pos;
    return S_OK;
}

class Input final : public IInStream, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_2(IInStream, ISequentialInStream)
    Session &s;
    int index;
    Int64 size, pos = 0;
public:
    Input(Session &s, int index, Int64 size) : s(s), index(index), size(size) {}
    Z7_COM7F_IMF(Seek(Int64 delta, UInt32 origin, UInt64 *result)) override {
        return seek(pos, size, delta, origin, result);
    }
    Z7_COM7F_IMF(Read(void *data, UInt32 count, UInt32 *done)) override {
        if (done) *done = 0;
        if (!count || pos >= size) return S_OK;
        auto e = s.env;
        if (e->ExceptionCheck()) return E_ABORT;
        const jint length = std::min<Int64>(size - pos, std::min(count, CHUNK));
        auto bytes = (jbyteArray)e->CallObjectMethod(s.peer, s.read, index, (jlong)pos, length);
        if (e->ExceptionCheck() || !bytes) return E_ABORT;
        const int n = e->GetArrayLength(bytes);
        if (n > 0 && n <= length) e->GetByteArrayRegion(bytes, 0, n, (jbyte *)data);
        e->DeleteLocalRef(bytes);
        if (!n || n > length || e->ExceptionCheck()) return E_FAIL;
        pos += n;
        if (done) *done = n;
        return S_OK;
    }
};

class Output final : public IOutStream, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_2(IOutStream, ISequentialOutStream)
    Session &s;
    Int64 size = 0, pos = 0;
public:
    explicit Output(Session &s) : s(s) {}
    Z7_COM7F_IMF(Seek(Int64 delta, UInt32 origin, UInt64 *result)) override {
        return seek(pos, size, delta, origin, result);
    }
    Z7_COM7F_IMF(SetSize(UInt64 n)) override {
        if (n > INT64_MAX || s.env->ExceptionCheck()) return E_ABORT;
        size = n;
        s.env->CallVoidMethod(s.peer, s.resize, (jlong)n);
        return s.env->ExceptionCheck() ? E_ABORT : S_OK;
    }
    Z7_COM7F_IMF(Write(const void *data, UInt32 count, UInt32 *done)) override {
        auto e = s.env;
        if (done) *done = 0;
        if (e->ExceptionCheck() || INT64_MAX - pos < count) return E_ABORT;
        const UInt32 n = std::min(count, CHUNK);
        auto bytes = e->NewByteArray(n);
        if (!bytes) return E_OUTOFMEMORY;
        e->SetByteArrayRegion(bytes, 0, n, (const jbyte *)data);
        if (!e->ExceptionCheck()) e->CallVoidMethod(s.peer, s.write, (jlong)pos, bytes);
        e->DeleteLocalRef(bytes);
        if (e->ExceptionCheck()) return E_ABORT;
        pos += n;
        size = std::max(size, pos);
        if (done) *done = n;
        return S_OK;
    }
};

class Open final : public IArchiveOpenCallback, public ICryptoGetTextPassword,
                   public IArchiveOpenVolumeCallback, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_3(IArchiveOpenCallback, ICryptoGetTextPassword, IArchiveOpenVolumeCallback)
    Session &s;
public:
    explicit Open(Session &s) : s(s) {}
    Z7_COM7F_IMF(GetProperty(PROPID id, PROPVARIANT *out)) override {
        // Empty tar archives contain only zero blocks; the handler needs the suffix.
        CPropVariant p;
        if (s.format == TAR && id == kpidName) p = L"archive.tar";
        p.Detach(out);
        return S_OK;
    }
    Z7_COM7F_IMF(GetStream(const wchar_t *, IInStream **stream)) override {
        *stream = nullptr;
        return S_FALSE;
    }
    Z7_COM7F_IMF(SetTotal(const UInt64 *, const UInt64 *)) override { return S_OK; }
    Z7_COM7F_IMF(SetCompleted(const UInt64 *, const UInt64 *)) override { return S_OK; }
    Z7_COM7F_IMF(CryptoGetTextPassword(BSTR *p)) override { return s.getPassword(p); }
};

class Extract final : public IArchiveExtractCallback, public ICryptoGetTextPassword, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_3(IArchiveExtractCallback, IProgress, ICryptoGetTextPassword)
    Session &s;
    UInt32 requested;
public:
    Extract(Session &s, UInt32 index) : s(s), requested(index) {}
    Z7_COM7F_IMF(SetTotal(UInt64)) override { return S_OK; }
    Z7_COM7F_IMF(SetCompleted(const UInt64 *)) override { return S_OK; }
    Z7_COM7F_IMF(CryptoGetTextPassword(BSTR *p)) override { return s.getPassword(p); }
    Z7_COM7F_IMF(GetStream(UInt32 index, ISequentialOutStream **stream, Int32 mode)) override {
        *stream = nullptr;
        // A solid block may also visit preceding entries in skip mode.
        if (index == requested && mode == NArchive::NExtract::NAskMode::kExtract) {
            CMyComPtr<ISequentialOutStream> out = new (std::nothrow) Output(s);
            if (!out) return E_OUTOFMEMORY;
            *stream = out.Detach();
        }
        return S_OK;
    }
    Z7_COM7F_IMF(PrepareOperation(Int32)) override { return S_OK; }
    Z7_COM7F_IMF(SetOperationResult(Int32 result)) override { return result == 0 ? S_OK : E_FAIL; }
};

class CountStream final : public ISequentialOutStream, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_1(ISequentialOutStream)
public:
    UInt64 size = 0;
    Z7_COM7F_IMF(Write(const void *, UInt32 count, UInt32 *processed)) override {
        size += count;
        if (processed) *processed = count;
        return S_OK;
    }
};

class Measure final : public IArchiveExtractCallback, public ICryptoGetTextPassword, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_3(IArchiveExtractCallback, IProgress, ICryptoGetTextPassword)
    Session &s;
public:
    CMyComPtr<ISequentialOutStream> counter;
    CountStream *rawCounter = nullptr;
    explicit Measure(Session &s) : s(s) {}
    Z7_COM7F_IMF(SetTotal(UInt64)) override { return S_OK; }
    Z7_COM7F_IMF(SetCompleted(const UInt64 *)) override { return S_OK; }
    Z7_COM7F_IMF(CryptoGetTextPassword(BSTR *p)) override { return s.getPassword(p); }
    Z7_COM7F_IMF(GetStream(UInt32 index, ISequentialOutStream **stream, Int32 mode)) override {
        *stream = nullptr;
        if (index != 0 || mode != NArchive::NExtract::NAskMode::kExtract) return S_OK;
        auto *raw = new (std::nothrow) CountStream();
        if (!raw) return E_OUTOFMEMORY;
        rawCounter = raw;
        counter = raw;
        counter->AddRef();
        *stream = counter.Interface();
        return S_OK;
    }
    Z7_COM7F_IMF(PrepareOperation(Int32)) override { return S_OK; }
    Z7_COM7F_IMF(SetOperationResult(Int32 result)) override { return result == 0 ? S_OK : E_FAIL; }
};

HRESULT measureSize(Session &s, IInArchive *archive, UInt64 *size) {
    auto *raw = new (std::nothrow) Measure(s);
    if (!raw) return E_OUTOFMEMORY;
    CMyComPtr<IArchiveExtractCallback> measure = raw;
    const UInt32 index = 0;
    RINOK(archive->Extract(&index, 1, false, measure));
    if (!raw->rawCounter || !raw->counter) return E_FAIL;
    *size = raw->rawCounter->size;
    return S_OK;
}

HRESULT list(Session &s, IInArchive *archive) {
    UInt32 count;
    RINOK(archive->GetNumberOfItems(&count))
    auto env = s.env;
    UInt64 measuredSize = 0;
    bool measured = false;
    for (UInt32 i = 0; i < count; ++i) {
        CPropVariant path, dir, size, time, encrypted;
        RINOK(archive->GetProperty(i, kpidPath, &path))
        RINOK(archive->GetProperty(i, kpidIsDir, &dir))
        RINOK(archive->GetProperty(i, kpidSize, &size))
        RINOK(archive->GetProperty(i, kpidMTime, &time))
        RINOK(archive->GetProperty(i, kpidEncrypted, &encrypted))
        const bool folder = dir.vt == VT_BOOL && dir.boolVal;
        std::wstring pathValue;
        if (path.vt == VT_BSTR && path.bstrVal) {
            for (unsigned j = 0, n = SysStringLen(path.bstrVal); j < n; ++j)
                pathValue.push_back(path.bstrVal[j]);
        } else if (!folder && !s.fallbackName.empty()) {
            pathValue = s.fallbackName;
        } else {
            return E_FAIL;
        }
        UInt64 itemSize = 0;
        if (!folder) {
            if (size.vt == VT_UI8) {
                itemSize = size.uhVal.QuadPart;
            } else if (s.format == BZIP2 || s.format == GZIP || s.format == XZ) {
                if (!measured) {
                    RINOK(measureSize(s, archive, &measuredSize));
                    measured = true;
                }
                itemSize = measuredSize;
            } else {
                return E_FAIL;
            }
        }
        jlong mtime = 0;
        if (time.vt == VT_FILETIME) {
            UInt64 ticks = ((UInt64)time.filetime.dwHighDateTime << 32) | time.filetime.dwLowDateTime;
            mtime = (jlong)(ticks / 10000) - WINDOWS_EPOCH_MS;
        }
        jstring name = javaString(env, pathValue);
        if (!name) return E_OUTOFMEMORY;
        env->CallVoidMethod(s.peer, s.record, name, folder, (jlong)itemSize,
                            mtime, encrypted.vt == VT_BOOL && encrypted.boolVal);
        env->DeleteLocalRef(name);
        if (env->ExceptionCheck()) return E_ABORT;
    }
    return S_OK;
}

struct Item {
    std::wstring path;
    int oldIndex;
    bool directory, renamed;
    Int64 size, time;
};

class Update final : public IArchiveUpdateCallback, public ICryptoGetTextPassword2, public CMyUnknownImp {
    Z7_COM_UNKNOWN_IMP_3(IArchiveUpdateCallback, IProgress, ICryptoGetTextPassword2)
    Session &s;
    IInArchive *original;
    std::vector<Item> items;
public:
    Update(Session &s, IInArchive *original, jobjectArray array) : s(s), original(original) {
        auto e = s.env;
        jclass cls = e->FindClass("io/furryr/addon/archive/UpdateItem");
        auto path = e->GetFieldID(cls, "path", "Ljava/lang/String;");
        auto old = e->GetFieldID(cls, "oldIndex", "I");
        auto dir = e->GetFieldID(cls, "directory", "Z");
        auto rename = e->GetFieldID(cls, "renamed", "Z");
        auto size = e->GetFieldID(cls, "size", "J");
        auto time = e->GetFieldID(cls, "modifiedAt", "J");
        for (int i = 0, n = e->GetArrayLength(array); i < n; ++i) {
            jobject entry = e->GetObjectArrayElement(array, i);
            auto name = (jstring)e->GetObjectField(entry, path);
            items.push_back({wide(e, name, s.format == SEVEN_Z), e->GetIntField(entry, old),
                !!e->GetBooleanField(entry, dir), !!e->GetBooleanField(entry, rename),
                e->GetLongField(entry, size), e->GetLongField(entry, time)});
            e->DeleteLocalRef(name);
            e->DeleteLocalRef(entry);
        }
    }
    Z7_COM7F_IMF(SetTotal(UInt64)) override { return S_OK; }
    Z7_COM7F_IMF(SetCompleted(const UInt64 *)) override { return S_OK; }
    Z7_COM7F_IMF(SetOperationResult(Int32 result)) override { return result == 0 ? S_OK : E_FAIL; }
    Z7_COM7F_IMF(CryptoGetTextPassword2(Int32 *defined, BSTR *p)) override {
        *defined = !s.password.empty();
        return *defined ? s.getPassword(p) : S_OK;
    }
    Z7_COM7F_IMF(GetUpdateItemInfo(UInt32 i, Int32 *data, Int32 *props, UInt32 *index)) override {
        const auto &item = items[i];
        if (data) *data = item.oldIndex < 0;
        if (props) *props = item.oldIndex < 0 || item.renamed;
        if (index) *index = item.oldIndex;
        return S_OK;
    }
    Z7_COM7F_IMF(GetProperty(UInt32 i, PROPID id, PROPVARIANT *out)) override {
        const auto &item = items[i];
        if (item.oldIndex >= 0 && id != kpidPath)
            return original->GetProperty(item.oldIndex, id, out);
        CPropVariant p;
        switch (id) {
            case kpidPath:
                p.vt = VT_BSTR;
                p.bstrVal = SysAllocString(item.path.c_str());
                if (!p.bstrVal) return E_OUTOFMEMORY;
                break;
            case kpidIsDir: p = item.directory; break;
            case kpidIsAnti: p = false; break;
            case kpidSize: p = (UInt64)item.size; break;
            case kpidMTime: {
                UInt64 ticks = (item.time + WINDOWS_EPOCH_MS) * 10000;
                p.vt = VT_FILETIME;
                p.filetime.dwLowDateTime = (UInt32)ticks;
                p.filetime.dwHighDateTime = (UInt32)(ticks >> 32);
                break;
            }
        }
        p.Detach(out);
        return S_OK;
    }
    Z7_COM7F_IMF(GetStream(UInt32 i, ISequentialInStream **out)) override {
        *out = nullptr;
        if (items[i].directory) return S_OK;
        CMyComPtr<ISequentialInStream> input = new (std::nothrow) Input(s, i, items[i].size);
        if (!input) return E_OUTOFMEMORY;
        *out = input.Detach();
        return S_OK;
    }
};

HRESULT run(Session &s, int format, Int64 length, int index, jobjectArray items,
            int level, const std::wstring &method) {
    const GUID cls = {0x23170f69, 0x40c1, 0x278a, {0x10,0,0,1,0x10,(Byte)format,0,0}};
    CMyComPtr<IInArchive> in;
    if (length >= 0) {
        RINOK(CreateObject(&cls, &IID_IInArchive, (void **)&in))
        CMyComPtr<IInStream> input = new Input(s, -1, length);
        CMyComPtr<IArchiveOpenCallback> open = new Open(s);
        const UInt64 search = 0;
        RINOK(in->Open(input, &search, open))
        if (!items) {
            if (index < 0) return list(s, in);
            CMyComPtr<IArchiveExtractCallback> extract = new Extract(s, index);
            const UInt32 target = index;
            return in->Extract(&target, 1, false, extract);
        }
    }
    CMyComPtr<IOutArchive> out;
    if (in) {
        RINOK(in->QueryInterface(IID_IOutArchive, (void **)&out))
    } else {
        RINOK(CreateObject(&cls, &IID_IOutArchive, (void **)&out))
    }
    if (format != TAR) {
        CMyComPtr<ISetProperties> props;
        RINOK(out->QueryInterface(IID_ISetProperties, (void **)&props))
        const wchar_t *names[] = {L"x", format == ZIP ? L"m" : L"0",
                                  format == ZIP ? L"cu" : L"s", format == ZIP ? L"em" : L"he"};
        CPropVariant values[4];
        values[0] = (UInt32)level;
        values[1] = method.c_str();
        values[2] = (format == ZIP); // UTF-8 ZIP names; non-solid 7z for fast random reads.
        if (format == ZIP) values[3] = L"AES256";
        if (format == SEVEN_Z) values[3] = true;
        RINOK(props->SetProperties(names, values, s.password.empty() ? 3 : 4))
    }
    CMyComPtr<IArchiveUpdateCallback> update = new Update(s, in, items);
    CMyComPtr<IOutStream> sink = new Output(s);
    return out->UpdateItems(sink, s.env->GetArrayLength(items), update);
}
} // namespace

extern "C" JNIEXPORT jint JNICALL Java_io_furryr_addon_archive_SevenZip_process(
        JNIEnv *env, jobject peer, jint format, jlong length, jint index, jstring password,
        jstring fallbackName, jobjectArray items, jint level, jstring method) {
    try {
        Session s{env, peer, format, wide(env, password, format == SEVEN_Z),
                  wide(env, fallbackName)};
        const auto result = run(s, format, length, index, items, level, wide(env, method));
        // A successful encrypted header already verified the password. Avoid
        // reading any file contents just to unlock the directory in that case.
        if (result == S_OK) return !items && index < 0 && s.asked ? 3 : 0;
        return s.asked && !items ? 2 : 1;
    } catch (...) {
        return 1;
    }
}
