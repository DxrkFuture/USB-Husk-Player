#pragma once
// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDriver.h  —  Enhanced USB Audio Class driver for Android
// ─────────────────────────────────────────────────────────────────────────────

#include <cstdint>
#include <cstring>
#include <vector>
#include <string>
#include <atomic>
#include <thread>
#include <memory>
#include <map>
#include <algorithm>
#include <mutex>
#include <condition_variable>
#include <chrono>
#include <functional>

#include "libusb.h"

#define USB_CLASS_AUDIO              0x01
#define USB_SUBCLASS_AUDIOCONTROL    0x01
#define USB_SUBCLASS_AUDIOSTREAMING  0x02

#define UAC1_AC_HEADER          0x01
#define UAC1_AC_INPUT_TERMINAL  0x02
#define UAC1_AC_OUTPUT_TERMINAL 0x03
#define UAC1_AC_FEATURE_UNIT    0x06
#define UAC1_AS_GENERAL         0x01
#define UAC1_AS_FORMAT_TYPE     0x02
#define UAC1_SET_CUR            0x01
#define UAC1_GET_CUR            0x81

#define UAC2_AC_HEADER          0x01
#define UAC2_AC_INPUT_TERMINAL  0x02
#define UAC2_AC_OUTPUT_TERMINAL 0x03
#define UAC2_AC_FEATURE_UNIT    0x06
#define UAC2_AC_CLOCK_SOURCE    0x0A
#define UAC2_AS_GENERAL         0x01
#define UAC2_AS_FORMAT_TYPE     0x02
#define UAC2_CS_CUR             0x01
#define UAC2_CS_RANGE           0x02

// Целевое время одного URB (~4 мс на High-Speed = 32 пакета):
// в 4 раза меньше xHCI IRQ и пробуждений UsbIsoEvent (~250/с вместо ~1000/с).
#define MAX_ISO_PACKET_SZ      1024
#define DEFAULT_RING_BUFFER_MS 1000

enum class UsbAudioFormatType {
    PCM_S16_LE, PCM_S24_3LE, PCM_S24_LE, PCM_S32_LE, PCM_F32, DSD_DoP24, UNKNOWN
};

struct UsbEndpointInfo {
    uint8_t  address         = 0;
    uint16_t max_packet_size = 0;
    uint8_t  interval        = 0;
    uint8_t  sync_type       = 0;
};

struct UsbAudioFormat {
    int                sample_rate      = 0;
    int                alt_setting      = 0;
    UsbAudioFormatType format_type      = UsbAudioFormatType::UNKNOWN;
    int                bytes_per_sample = 3;
    int                bit_depth        = 24;
    int                channels         = 2;
    bool               is_dsd           = false;
    std::string        name;
    UsbEndpointInfo    endpoint;
    UsbEndpointInfo    feedback_endpoint;
    bool               has_feedback     = false;
    int     uac_version      = 1;
    uint8_t clock_source_id  = 0;
    uint8_t feature_unit_id  = 0;
    bool    has_clock_source = false;
};

struct UsbClockSource   { uint8_t id = 0, attributes = 0, controls = 0; };
struct UsbClockSelector { uint8_t id = 0; std::vector<uint8_t> source_ids; };
struct UsbInputTerminal { uint8_t id = 0, clock_source_id = 0; uint16_t type = 0; };
struct UsbOutputTerminal{ uint8_t id = 0, source_id = 0, clock_source_id = 0; uint16_t type = 0; };
struct UsbFeatureUnit   {
    uint8_t id = 0, source_id = 0;
    uint8_t mute_mask = 0; // bit 0: ch0 (master), bit 1: ch1 (L), bit 2: ch2 (R)
    uint8_t vol_mask  = 0;
};

// ─────────────────────────────────────────────────────────────────────────────
// AudioRingBuffer — lock-free SPSC
// ─────────────────────────────────────────────────────────────────────────────
class AudioRingBuffer {
public:
    explicit AudioRingBuffer(size_t capacity_bytes)
            : cap_(capacity_bytes + 1), buf_(cap_, 0), rd_(0), wr_(0) {}

    AudioRingBuffer(const AudioRingBuffer&) = delete;
    AudioRingBuffer& operator=(const AudioRingBuffer&) = delete;

    size_t size() const {
        size_t w = wr_.load(std::memory_order_acquire);
        size_t r = rd_.load(std::memory_order_acquire);
        return (w >= r) ? (w - r) : (cap_ - r + w);
    }
    size_t free_space() const { return cap_ - 1 - size(); }
    bool   empty()      const { return size() == 0; }
    size_t capacity()   const { return cap_ - 1; }

    size_t write(const uint8_t* src, size_t len) {
        size_t avail = free_space();
        if (avail == 0) return 0;
        if (len > avail) len = avail;
        size_t w = wr_.load(std::memory_order_relaxed);
        size_t first = std::min(len, cap_ - w);
        std::memcpy(buf_.data() + w, src, first);
        if (len > first) std::memcpy(buf_.data(), src + first, len - first);
        wr_.store((w + len) % cap_, std::memory_order_release);
        return len;
    }

    size_t read(uint8_t* dst, size_t len) {
        size_t avail = size();
        if (avail == 0) { std::memset(dst, 0, len); return 0; }
        size_t to_read = std::min(len, avail);
        size_t r = rd_.load(std::memory_order_relaxed);
        size_t first = std::min(to_read, cap_ - r);
        std::memcpy(dst, buf_.data() + r, first);
        if (to_read > first) std::memcpy(dst + first, buf_.data(), to_read - first);
        if (to_read < len) std::memset(dst + to_read, 0, len - to_read);
        rd_.store((r + to_read) % cap_, std::memory_order_release);
        return to_read;
    }

    void reset() {
        rd_.store(0, std::memory_order_relaxed);
        wr_.store(0, std::memory_order_relaxed);
    }

    // Consumer-only SPSC discard: advances rd_ up to the latest wr_
    // without touching producer-owned wr_.
    void discard_all() {
        rd_.store(wr_.load(std::memory_order_acquire), std::memory_order_release);
    }

private:
    const size_t         cap_;
    std::vector<uint8_t> buf_;
    alignas(64) std::atomic<size_t> rd_;
    alignas(64) std::atomic<size_t> wr_;
};

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDescriptorParser
// ─────────────────────────────────────────────────────────────────────────────
class UsbAudioDescriptorParser {
public:
    UsbAudioDescriptorParser(libusb_device* dev, libusb_device_handle* h)
            : device_(dev), handle_(h) {}

    bool parse();
    int  get_uac_version() const { return uac_version_; }

    const std::vector<UsbAudioFormat>& get_formats(uint8_t iface) const {
        static const std::vector<UsbAudioFormat> empty;
        auto it = formats_by_interface_.find(iface);
        return (it != formats_by_interface_.end()) ? it->second : empty;
    }
    const std::vector<UsbClockSource>& get_clock_sources() const { return clock_sources_; }
    const std::vector<UsbFeatureUnit>& get_feature_units()  const { return feature_units_; }
    int get_ac_interface() const { return ac_interface_num_; }

    uint8_t find_playback_feature_unit() const;
    uint8_t find_playback_clock_source(uint8_t terminal_link) const;
    const UsbFeatureUnit* get_feature_unit(uint8_t id) const;

private:
    libusb_device*        device_;
    libusb_device_handle* handle_;
    int                   uac_version_ = 0;
    int                   ac_interface_num_ = 0;
    std::vector<UsbClockSource>                    clock_sources_;
    std::vector<UsbClockSelector>                  clock_selectors_;
    std::vector<UsbInputTerminal>                  input_terminals_;
    std::vector<UsbOutputTerminal>                 output_terminals_;
    std::vector<UsbFeatureUnit>                    feature_units_;
    std::map<uint8_t, std::vector<UsbAudioFormat>> formats_by_interface_;

    void             parse_audio_control(const libusb_interface_descriptor* desc);
    void             parse_audio_streaming(const libusb_interface_descriptor* desc);
    void             parse_clock_source(const uint8_t* data, int len);
    void             parse_feature_unit(const uint8_t* data, int len);
    std::vector<int> query_uac2_sample_rates(uint8_t clock_id);
};

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioEnhancedDriver
// ─────────────────────────────────────────────────────────────────────────────
class UsbAudioEnhancedDriver {
public:
    UsbAudioEnhancedDriver();
    ~UsbAudioEnhancedDriver();

    bool open(libusb_context* ctx, uint16_t vid, uint16_t pid, int fd, bool use_android_fd);
    void close();

    void setBufferMs(int ms) { buffer_ms_ = std::max(50, std::min(4000, ms)); }
    int  getBufferMs() const { return buffer_ms_; }

    void setPrebufferMs(int ms) { prebuffer_ms_ = std::max(20, std::min(1500, ms)); }
    int  getPrebufferMs() const { return prebuffer_ms_; }

    const std::vector<UsbAudioFormat>& get_available_formats() const { return available_formats_; }
    const UsbAudioFormat* find_best_format(int sample_rate, int bit_depth, bool want_dsd) const;
    bool set_audio_format(const UsbAudioFormat& fmt);

    bool setup_transfers();
    bool setup_feedback();
    void start();
    void stop();
    bool is_running() const { return running_.load(); }

    void mute();
    bool unmute();
    bool is_muted() const { return muted_.load(std::memory_order_relaxed); }

    void drain_and_mute();

    int get_buffered_ms() const {
        if (!ring_buf_ || current_format_.sample_rate <= 0) return 0;
        const int ch = std::max(1, current_format_.channels);
        const size_t frame_bytes = (size_t)std::max(1, current_format_.bytes_per_sample) * (size_t)ch;
        const size_t frames = ring_buf_->size() / frame_bytes;
        return (int)((frames * 1000) / (size_t)current_format_.sample_rate);
    }

    size_t  push_audio(const uint8_t* data, size_t size);
    ssize_t push_audio_blocking(const uint8_t* data, size_t size);

    void flush_ring_buffer() {
        seek_interrupt_.store(true, std::memory_order_release);
        flush_pending_.store(true,  std::memory_order_release);
        arm_prebuffer(20);
        write_cv_.notify_all();
    }

    void arm_settle(int ms);

    bool set_volume(int volume_percent);
    int  get_volume();
    bool set_hw_mute(bool mute);

    // Снимает аппаратный MUTE и выставляет 0 dB на playback Feature Unit.
    // Вызывать ТОЛЬКО когда event_thread_ не запущен (до start())!
    bool ensure_hw_unmuted_and_unity();

    libusb_device_handle*  get_handle()         const { return handle_; }
    const UsbAudioFormat&  get_current_format() const { return current_format_; }
    uint32_t               underrun_count()     const { return underrun_count_.load(); }

    bool is_format_configured() const { return format_configured_; }
    int  active_alt_setting()   const { return active_alt_setting_; }

    std::atomic<int> fade_out_total_{0};
    std::atomic<int> fade_in_remaining_{0};
    std::atomic<int> fade_out_remaining_{0};
    std::atomic<int> fade_in_total_{0};

private:
    libusb_context*       ctx_    = nullptr;
    libusb_device_handle* handle_ = nullptr;
    libusb_device*        device_ = nullptr;

    std::atomic<bool>   running_{false};
    std::atomic<bool>   stop_requested_{false};
    std::atomic<double> actual_samples_per_uframe_{6.0};
    double              uframes_per_sec_ = 8000.0;
    int                 active_num_transfers_ = 8;
    int                 active_packets_per_urb_ = 32;

    std::vector<libusb_transfer*>     transfers_;
    std::vector<uint8_t*>             dma_buffers_;
    std::vector<size_t>               dma_buffer_sizes_;
    std::vector<std::vector<uint8_t>> buffers_;

    std::thread      event_thread_;
    std::atomic<int> active_transfers_{0};

    libusb_transfer*     feedback_transfer_ = nullptr;
    std::vector<uint8_t> feedback_buffer_;

    UsbAudioFormat current_format_;
    double         sample_accumulator_ = 0.0;
    int            audio_interface_    = 1;
    int            uac_version_        = 1;
    uint8_t        feature_unit_id_    = 0;
    int            ac_interface_       = 0;
    std::atomic<bool> hw_muted_{false};
    std::vector<int> claimed_interfaces_;
    std::vector<int> detached_interfaces_;

    int  active_alt_setting_ = -1;
    bool format_configured_  = false;

    std::unique_ptr<UsbAudioDescriptorParser> parser_;
    std::vector<UsbAudioFormat>               available_formats_;

    int                              buffer_ms_ = DEFAULT_RING_BUFFER_MS;
    int                              prebuffer_ms_ = 40;
    std::unique_ptr<AudioRingBuffer> ring_buf_;

    std::atomic<uint32_t> underrun_count_{0};

    double calc_uframes_per_sec(const UsbAudioFormat& fmt) const;
    int    in_flight_ms() const;

    bool set_sample_rate_uac1(int sample_rate);
    bool set_sample_rate_uac2(int sample_rate, uint8_t clock_id);

    void fill_transfer_buffer(uint8_t* buf, size_t len);
    void process_feedback_data(const uint8_t* data, int fb_len);

    void free_transfers();
    void free_feedback();

    std::atomic<size_t> prebuffer_threshold_bytes_{0};
    void arm_prebuffer(int prebuffer_ms = 20) {
        if (prebuffer_ms <= 0 || current_format_.sample_rate <= 0) {
            prebuffer_threshold_bytes_.store(0, std::memory_order_relaxed);
            return;
        }
        const int ch = std::max(1, current_format_.channels);
        const uint64_t thr64 = (uint64_t)current_format_.sample_rate * (uint64_t)ch
                               * (uint64_t)std::max(1, current_format_.bytes_per_sample)
                               * (uint64_t)prebuffer_ms / 1000ULL;
        const size_t threshold = (size_t)std::min<uint64_t>(thr64, 16ULL * 1024ULL * 1024ULL);
        prebuffer_threshold_bytes_.store(threshold, std::memory_order_relaxed);
    }

    std::atomic<bool> flush_pending_{false};
    std::atomic<bool> discard_pending_{false};
    std::atomic<bool> seek_interrupt_{false};
    std::atomic<bool> muted_{false};
    std::atomic<int64_t> settle_until_ns_{0};

    bool underrun_episode_ = false;
    std::atomic<bool> audible_{false};
    uint32_t dither_state_ = 0x2545F491u;

    void write_silence(uint8_t* buf, size_t len);

    static void transfer_callback(libusb_transfer* transfer);
    static void feedback_callback(libusb_transfer* transfer);
    std::mutex stop_mutex_;
    std::mutex write_mutex_;
    std::condition_variable write_cv_;
};