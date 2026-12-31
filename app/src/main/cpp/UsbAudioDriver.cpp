#include "UsbAudioDriver.h"
#include <cmath>
#include <algorithm>
#include <android/log.h>
#include <pthread.h>
#include <sched.h>
#include <time.h>
#include <dlfcn.h>
#include <sys/resource.h>
#include <unistd.h>

#define LOG_TAG "UsbAudioDriver"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

static void sleep_ms(long ms) {
    if (ms <= 0) return;
    struct timespec ts;
    ts.tv_sec  = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, nullptr);
}

static constexpr bool kSilenceDither = true;

// ВАЖНО ДЛЯ XMOS (FiiO BTR15) и Scarlett:
// При смене alt_setting (когда меняется размер сэмпла 16/24/32 бит) НЕЛЬЗЯ
// прыгать из alt N в alt M без alt 0 — иначе FIFO приёмника XMOS не сбрасывает
// счётчик байтов subslot'а, и 3-байтовые/4-байтовые сэмплы сдвигаются, давая белый шум!
// При этом смена частоты внутри одного alt_setting (alt_already_active) идёт напрямую без alt 0.
static constexpr bool kDirectAltSwitch = false;

static int64_t mono_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static inline float smooth_fade_in_gain(float t) {
    if (t <= 0.0f) return 0.0f;
    if (t >= 1.0f) return 1.0f;
    return t * t * (3.0f - 2.0f * t);
}

static inline float smooth_fade_out_gain(float t) {
    return 1.0f - smooth_fade_in_gain(t);
}

static inline void scale_frame_samples(uint8_t* frame_ptr, int bps, int channels, float scale) {
    if (bps == 2) {
        int16_t* p = reinterpret_cast<int16_t*>(frame_ptr);
        for (int c = 0; c < channels; ++c) {
            p[c] = (int16_t)((float)p[c] * scale);
        }
    } else if (bps == 3) {
        uint8_t* p = frame_ptr;
        for (int c = 0; c < channels; ++c, p += 3) {
            int32_t v = (int32_t)p[0] | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
            if (v & 0x00800000) v |= (int32_t)0xFF000000;
            v = (int32_t)((float)v * scale);
            p[0] = (uint8_t)(v & 0xFF);
            p[1] = (uint8_t)((v >> 8) & 0xFF);
            p[2] = (uint8_t)((v >> 16) & 0xFF);
        }
    } else if (bps == 4) {
        int32_t* p = reinterpret_cast<int32_t*>(frame_ptr);
        for (int c = 0; c < channels; ++c) {
            p[c] = (int32_t)((double)p[c] * (double)scale);
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDescriptorParser
// ─────────────────────────────────────────────────────────────────────────────

bool UsbAudioDescriptorParser::parse() {
    libusb_config_descriptor* config = nullptr;
    int r = libusb_get_active_config_descriptor(device_, &config);
    if (r < 0) {
        LOGE("get_active_config_descriptor: %s", libusb_error_name(r));
        return false;
    }

    LOGI("Parsing descriptors: %d interface(s)", (int)config->bNumInterfaces);

    // Проход 1: AudioControl. Парсим СНАЧАЛА, чтобы uac_version_, clock_sources_,
    // feature_units_ и топология терминалов (включая микрофон) были известны
    // до разбора AudioStreaming. Иначе выбор Clock Source / Feature Unit
    // зависит от порядка интерфейсов в дескрипторе.
    for (int i = 0; i < (int)config->bNumInterfaces; i++) {
        const libusb_interface* iface = &config->interface[i];
        for (int j = 0; j < iface->num_altsetting; j++) {
            const libusb_interface_descriptor* alt = &iface->altsetting[j];
            if (alt->bInterfaceClass != USB_CLASS_AUDIO ||
                alt->bInterfaceSubClass != USB_SUBCLASS_AUDIOCONTROL) {
                continue;
            }
            LOGI("  AudioControl iface=%d alt=%d",
                 (int)alt->bInterfaceNumber, (int)alt->bAlternateSetting);
            ac_interface_num_ = alt->bInterfaceNumber;
            // bInterfaceProtocol 0x20 = UAC2 (IP version 2.0). Нужен, чтобы
            // разбирать FeatureUnit/ClockSource даже если AC Header идёт позже.
            if (alt->bInterfaceProtocol == 0x20 && uac_version_ == 0) {
                uac_version_ = 2;
            }
            parse_audio_control(alt);
        }
    }

    // Проход 2: AudioStreaming (только рабочие alt settings).
    for (int i = 0; i < (int)config->bNumInterfaces; i++) {
        const libusb_interface* iface = &config->interface[i];
        for (int j = 0; j < iface->num_altsetting; j++) {
            const libusb_interface_descriptor* alt = &iface->altsetting[j];
            if (alt->bInterfaceClass != USB_CLASS_AUDIO ||
                alt->bInterfaceSubClass != USB_SUBCLASS_AUDIOSTREAMING ||
                alt->bAlternateSetting == 0) {
                continue;
            }
            if (uac_version_ == 0 && alt->bInterfaceProtocol == 0x20) {
                uac_version_ = 2;
            }
            LOGI("  AudioStreaming iface=%d alt=%d",
                 (int)alt->bInterfaceNumber, (int)alt->bAlternateSetting);
            parse_audio_streaming(alt);
        }
    }

    libusb_free_config_descriptor(config);

    int total_formats = 0;
    for (auto it = formats_by_interface_.begin(); it != formats_by_interface_.end(); ++it) {
        LOGI("  Interface %d has %zu formats", (int)it->first, it->second.size());
        total_formats += (int)it->second.size();
    }

    LOGI("Parsing done: %d format(s), UAC%d",
         total_formats, uac_version_ ? uac_version_ : 1);
    return true;
}

void UsbAudioDescriptorParser::parse_audio_control(
        const libusb_interface_descriptor* desc)
{
    const uint8_t* extra     = desc->extra;
    int            extra_len = desc->extra_length;
    int            pos       = 0;

    while (pos < extra_len) {
        if (pos + 2 > extra_len) break;
        uint8_t bLen  = extra[pos];
        uint8_t bType = extra[pos + 1];
        if (bLen < 2 || pos + bLen > extra_len) break;

        if (bType == 0x24 && pos + 3 <= extra_len) {
            uint8_t subtype = extra[pos + 2];

            if (subtype == UAC1_AC_HEADER && pos + 5 <= extra_len) {
                uint16_t bcdADC = (uint16_t)(extra[pos + 3] | (extra[pos + 4] << 8));
                uac_version_ = (bcdADC >= 0x0200) ? 2 : 1;
                LOGI("  UAC%d (bcd=0x%04X)", uac_version_, (int)bcdADC);
            } else if (subtype == UAC1_AC_INPUT_TERMINAL && bLen >= 6) {
                UsbInputTerminal it;
                it.id   = extra[pos + 3];
                it.type = (uint16_t)(extra[pos + 4] | (extra[pos + 5] << 8));
                if (uac_version_ == 2 && bLen >= 8) {
                    it.clock_source_id = extra[pos + 7];
                }
                input_terminals_.push_back(it);
                LOGI("    InputTerminal id=%d type=0x%04X clk=%d",
                     (int)it.id, (int)it.type, (int)it.clock_source_id);
            } else if (subtype == UAC1_AC_OUTPUT_TERMINAL && bLen >= 8) {
                UsbOutputTerminal ot;
                ot.id        = extra[pos + 3];
                ot.type      = (uint16_t)(extra[pos + 4] | (extra[pos + 5] << 8));
                ot.source_id = extra[pos + 7];
                if (uac_version_ == 2 && bLen >= 9) {
                    ot.clock_source_id = extra[pos + 8];
                }
                output_terminals_.push_back(ot);
                LOGI("    OutputTerminal id=%d type=0x%04X src=%d clk=%d",
                     (int)ot.id, (int)ot.type, (int)ot.source_id, (int)ot.clock_source_id);
            } else if (subtype == UAC2_AC_CLOCK_SOURCE) {
                parse_clock_source(extra + pos, (int)bLen);
            } else if (subtype == 0x0B /* CLOCK_SELECTOR */ && uac_version_ == 2 && bLen >= 6) {
                UsbClockSelector sel;
                sel.id = extra[pos + 3];
                uint8_t pins = extra[pos + 4];
                for (uint8_t p = 0; p < pins && (5 + p) < bLen; ++p) {
                    sel.source_ids.push_back(extra[pos + 5 + p]);
                }
                clock_selectors_.push_back(sel);
                LOGI("    ClockSelector id=%d sources=%zu", (int)sel.id, sel.source_ids.size());
            } else if (subtype == UAC1_AC_FEATURE_UNIT || subtype == UAC2_AC_FEATURE_UNIT) {
                parse_feature_unit(extra + pos, (int)bLen);
            }
        }
        pos += bLen;
    }
}

void UsbAudioDescriptorParser::parse_clock_source(const uint8_t* data, int len) {
    if (len < 8) return;
    UsbClockSource cs;
    cs.id         = data[3];
    cs.attributes = data[4];
    cs.controls   = data[5];
    clock_sources_.push_back(cs);
    LOGI("    ClockSource id=%d ctrl=0x%02X", (int)cs.id, (int)cs.controls);
}

void UsbAudioDescriptorParser::parse_feature_unit(const uint8_t* data, int len) {
    if (len < 6) return;
    UsbFeatureUnit fu;
    fu.id        = data[3];
    fu.source_id = data[4];

    if (uac_version_ == 2 && len >= 10) {
        // bmaControls[0] = master (ch0), далее по 4 байта на канал.
        const int chs = (len - 6) / 4;
        for (int c = 0; c < chs && c < 3; ++c) {
            const int off = 5 + c * 4;
            const uint32_t bm = (uint32_t)data[off] |
                                ((uint32_t)data[off + 1] << 8) |
                                ((uint32_t)data[off + 2] << 16) |
                                ((uint32_t)data[off + 3] << 24);
            if ((bm & 0x03u) == 0x03u)        fu.mute_mask |= (uint8_t)(1u << c);
            if (((bm >> 2) & 0x03u) == 0x03u) fu.vol_mask  |= (uint8_t)(1u << c);
        }
    } else if (uac_version_ == 1 && len >= 7) {
        const int csize = data[5];
        if (csize >= 1) {
            const int chs = (len - 7) / csize;
            for (int c = 0; c < chs && c < 3; ++c) {
                const uint8_t bm = data[6 + c * csize];
                if (bm & 0x01u) fu.mute_mask |= (uint8_t)(1u << c);
                if (bm & 0x02u) fu.vol_mask  |= (uint8_t)(1u << c);
            }
        }
    }

    feature_units_.push_back(fu);
    LOGI("    FeatureUnit id=%d src=%d mute_mask=0x%02X vol_mask=0x%02X",
         (int)fu.id, (int)fu.source_id, (int)fu.mute_mask, (int)fu.vol_mask);
}

const UsbFeatureUnit* UsbAudioDescriptorParser::get_feature_unit(uint8_t id) const {
    for (const auto& fu : feature_units_) {
        if (fu.id == id) return &fu;
    }
    return nullptr;
}

uint8_t UsbAudioDescriptorParser::find_playback_feature_unit() const {
    // 1. Output Terminal, который ведёт НА наушники/динамики (не USB Streaming
    //    0x0101 — это вход микрофона в телефон/ПК), и его источник — FeatureUnit.
    for (const auto& ot : output_terminals_) {
        if (ot.type == 0x0101) continue;
        if (const auto* fu = get_feature_unit(ot.source_id)) {
            return fu->id;
        }
    }
    // 2. Fallback: FeatureUnit, чей source — USB Streaming InputTerminal (0x0101),
    //    то есть поток, идущий из телефона в ЦАП.
    for (const auto& fu : feature_units_) {
        for (const auto& it : input_terminals_) {
            if (it.id == fu.source_id && it.type == 0x0101) {
                return fu.id;
            }
        }
    }
    return feature_units_.empty() ? 0 : feature_units_[0].id;
}

uint8_t UsbAudioDescriptorParser::find_playback_clock_source(uint8_t terminal_link) const {
    auto resolve_clock = [&](uint8_t cid) -> uint8_t {
        for (const auto& cs : clock_sources_) {
            if (cs.id == cid) return cid;
        }
        for (const auto& sel : clock_selectors_) {
            if (sel.id == cid && !sel.source_ids.empty()) {
                return sel.source_ids[0];
            }
        }
        return 0;
    };

    // bTerminalLink у AudioStreaming указывает на Input Terminal, который
    // питает поток. Для playback это USB Streaming (0x0101), и именно его
    // bCSourceID — частота DAC-клока, а не клок микрофона.
    if (terminal_link != 0) {
        for (const auto& it : input_terminals_) {
            if (it.id == terminal_link && it.clock_source_id != 0) {
                const uint8_t c = resolve_clock(it.clock_source_id);
                if (c != 0) return c;
            }
        }
    }

    // bTerminalLink неизвестен/не найден: берём клок USB Streaming Input
    // Terminal (0x0101), то есть playback-потока, а не микрофона.
    for (const auto& it : input_terminals_) {
        if (it.type == 0x0101 && it.clock_source_id != 0) {
            const uint8_t c = resolve_clock(it.clock_source_id);
            if (c != 0) return c;
        }
    }

    return clock_sources_.empty() ? 0 : clock_sources_[0].id;
}

std::vector<int> UsbAudioDescriptorParser::query_uac2_sample_rates(uint8_t clock_id) {
    std::vector<int> rates;
    uint8_t buf[2 + 12 * 16] = {};

    int r = -1;
    // Сначала пробуем реальный ac_interface_num_, затем 0..2
    const uint8_t try_ifs[] = { (uint8_t)ac_interface_num_, 0, 1, 2 };
    for (uint8_t ac_if : try_ifs) {
        r = libusb_control_transfer(handle_,
                                    0xA1,
                                    UAC2_CS_RANGE,
                                    0x0100,
                                    (uint16_t)((clock_id << 8) | ac_if),
                                    buf, (uint16_t)sizeof(buf), 300);
        if (r >= 4) {
            LOGI("    UAC2 GET_RANGE clock %d on AC if %d: %d bytes",
                 (int)clock_id, (int)ac_if, r);
            break;
        }
    }

    if (r < 4) {
        LOGW("    UAC2 GET_RANGE clock %d: %s", (int)clock_id, libusb_error_name(r));
        uint8_t cur[4] = {};
        int rc = libusb_control_transfer(handle_,
                                         0xA1, UAC2_CS_CUR, 0x0100,
                                         (uint16_t)((clock_id << 8) | (uint8_t)ac_interface_num_),
                                         cur, 4, 300);
        if (rc == 4) {
            uint32_t freq = (uint32_t)(cur[0]|(cur[1]<<8)|(cur[2]<<16)|(cur[3]<<24));
            if (freq >= 8000 && freq <= 768000) {
                LOGI("    UAC2 GET_CUR rate=%u (range unavailable)", freq);
                rates.push_back((int)freq);
            }
        }
        return rates;
    }

    uint16_t num_ranges = (uint16_t)(buf[0] | (buf[1] << 8));
    LOGI("    UAC2 clock %d: %d range(s)", (int)clock_id, (int)num_ranges);

    int pos = 2;
    for (int i = 0; i < (int)num_ranges && pos + 12 <= r; i++, pos += 12) {
        uint32_t lo   = (uint32_t)(buf[pos]|(buf[pos+1]<<8)|(buf[pos+2]<<16)|(buf[pos+3]<<24));
        uint32_t hi   = (uint32_t)(buf[pos+4]|(buf[pos+5]<<8)|(buf[pos+6]<<16)|(buf[pos+7]<<24));
        uint32_t step = (uint32_t)(buf[pos+8]|(buf[pos+9]<<8)|(buf[pos+10]<<16)|(buf[pos+11]<<24));

        if (step == 0 || lo == hi) {
            if (lo > 0) rates.push_back((int)lo);
        } else {
            static const int kStd[] = {
                    44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 0
            };
            for (int k = 0; kStd[k]; k++)
                if ((uint32_t)kStd[k] >= lo && (uint32_t)kStd[k] <= hi)
                    rates.push_back(kStd[k]);
            if (rates.empty() && lo > 0)
                rates.push_back((int)lo);
        }
    }
    return rates;
}

void UsbAudioDescriptorParser::parse_audio_streaming(
        const libusb_interface_descriptor* desc)
{
    const uint8_t* extra     = desc->extra;
    int            extra_len = desc->extra_length;
    int            pos       = 0;

    int      format_tag     = 0x01;
    int      bit_resolution = 0;
    int      subslot_size   = 0;
    int      nr_channels    = 2;
    uint8_t  clock_id       = 0;
    uint8_t  terminal_link  = 0;
    std::vector<int> sample_rates;

    UsbAudioFormat fmt;
    fmt.alt_setting = desc->bAlternateSetting;
    fmt.uac_version = uac_version_;

    while (pos < extra_len) {
        if (pos + 2 > extra_len) break;
        uint8_t bLen  = extra[pos];
        uint8_t bType = extra[pos + 1];
        if (bLen < 2 || pos + bLen > extra_len) break;

        if (bType == 0x24 && pos + 3 <= extra_len) {
            uint8_t subtype = extra[pos + 2];

            if (subtype == UAC1_AS_GENERAL) {
                if (bLen >= 4) terminal_link = extra[pos + 3];
                if (uac_version_ == 2 && bLen >= 10) {
                    uint8_t fmt_type = extra[pos + 5];
                    uint32_t bmFormats = (uint32_t)(
                            extra[pos + 6] | (extra[pos + 7] << 8) |
                            (extra[pos + 8] << 16) | (extra[pos + 9] << 24));
                    if (bLen >= 11 && extra[pos + 10] > 0) {
                        nr_channels = extra[pos + 10];
                    }
                    format_tag = (fmt_type == 0x01 && (bmFormats & 0x1)) ? 0x01 : 0x00;
                } else if (bLen >= 7) {
                    // UAC1: bTerminalLink(3), bDelay(4), wFormatTag(5..6)
                    format_tag = extra[pos + 5] | (extra[pos + 6] << 8);
                }
            } else if (subtype == UAC1_AS_FORMAT_TYPE) {
                if (uac_version_ == 2 && bLen >= 6) {
                    subslot_size   = extra[pos + 4];
                    bit_resolution = extra[pos + 5];
                } else if (bLen >= 8) {
                    if (extra[pos + 4] > 0) nr_channels = extra[pos + 4];
                    subslot_size       = extra[pos + 5];
                    bit_resolution     = extra[pos + 6];
                    uint8_t freq_type  = extra[pos + 7];

                    if (freq_type == 0) {
                        if (bLen >= 14) {
                            uint32_t lo = (uint32_t)(extra[pos+8]|(extra[pos+9]<<8)|(extra[pos+10]<<16));
                            uint32_t hi = (uint32_t)(extra[pos+11]|(extra[pos+12]<<8)|(extra[pos+13]<<16));
                            static const int kStd[] = {
                                    44100,48000,88200,96000,176400,192000,352800,384000,0
                            };
                            for (int k = 0; kStd[k]; k++)
                                if ((uint32_t)kStd[k] >= lo && (uint32_t)kStd[k] <= hi)
                                    sample_rates.push_back(kStd[k]);
                        }
                    } else {
                        int n = (int)freq_type;
                        for (int k = 0; k < n; k++) {
                            int off = pos + 8 + k * 3;
                            if (off + 3 > extra_len) break;
                            uint32_t f = (uint32_t)(extra[off]|(extra[off+1]<<8)|(extra[off+2]<<16));
                            if (f > 0) sample_rates.push_back((int)f);
                        }
                    }
                }
            }
        }
        pos += bLen;
    }

    for (int k = 0; k < (int)desc->bNumEndpoints; k++) {
        const libusb_endpoint_descriptor* ep = &desc->endpoint[k];
        if ((ep->bmAttributes & 0x03) != LIBUSB_TRANSFER_TYPE_ISOCHRONOUS) continue;

        UsbEndpointInfo epi;
        epi.address  = ep->bEndpointAddress;
        {
            int base = ep->wMaxPacketSize & 0x07FF;
            int mult = ((ep->wMaxPacketSize >> 11) & 0x03) + 1;
            epi.max_packet_size = (uint16_t)(base * mult);
        }
        epi.interval  = ep->bInterval;
        epi.sync_type = (uint8_t)(ep->bmAttributes & 0x0C);

        bool is_in = (ep->bEndpointAddress & 0x80) != 0;
        uint8_t usage = (uint8_t)((ep->bmAttributes >> 4) & 0x03);
        if (is_in || usage == 1) {
            fmt.feedback_endpoint = epi;
            fmt.has_feedback      = true;
            LOGI("    Feedback EP 0x%02X maxPkt=%d",
                 (int)epi.address, (int)epi.max_packet_size);
        } else {
            fmt.endpoint = epi;
            LOGI("    Audio OUT EP 0x%02X maxPkt=%d",
                 (int)epi.address, (int)epi.max_packet_size);
        }
    }

    if (fmt.endpoint.address == 0 || fmt.endpoint.max_packet_size == 0) {
        return;
    }

    if (uac_version_ == 2) {
        // bTerminalLink → Input Terminal конкретного потока: именно его Clock
        // Source является DAC-клоком (а не клок микрофона).
        const uint8_t resolved = find_playback_clock_source(terminal_link);
        if (resolved != 0) clock_id = resolved;
    }

    if (uac_version_ == 2 && sample_rates.empty()) {
        std::vector<uint8_t> clocks;
        if (clock_id != 0) clocks.push_back(clock_id);
        for (const auto& cs : clock_sources_) {
            if (std::find(clocks.begin(), clocks.end(), cs.id) == clocks.end())
                clocks.push_back(cs.id);
        }
        for (uint8_t cid : clocks) {
            sample_rates = query_uac2_sample_rates(cid);
            if (!sample_rates.empty()) {
                clock_id = cid;
                break;
            }
        }
    }

    if (sample_rates.empty()) {
        bool dsd_tag = (format_tag != 0x01);
        if (dsd_tag) {
            sample_rates = {88200, 176400, 352800};
        } else {
            static const int kStd[] = {
                    44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 0
            };
            int bps_guess = (subslot_size > 0) ? subslot_size
                                               : ((bit_resolution > 0) ? ((bit_resolution + 7) / 8) : 2);
            if (bps_guess < 2) bps_guess = 2;
            int max_pkt = (int)fmt.endpoint.max_packet_size;
            for (int i = 0; kStd[i]; i++) {
                int need = (kStd[i] * nr_channels * bps_guess) / 8000;
                if (need < 1) need = 1;
                if (max_pkt <= 0 || need <= max_pkt * 2)
                    sample_rates.push_back(kStd[i]);
            }
            if (sample_rates.empty()) {
                for (int i = 0; kStd[i]; i++) sample_rates.push_back(kStd[i]);
            }
        }
    }

    if (bit_resolution == 0) {
        switch (desc->bAlternateSetting) {
            case 1: bit_resolution = 16; break;
            case 2: bit_resolution = 24; break;
            default: bit_resolution = 32; break;
        }
    }

    fmt.clock_source_id  = clock_id;
    fmt.has_clock_source = (clock_id != 0);

    if (!clock_sources_.empty()) {
        bool found = false;
        for (size_t i = 0; i < clock_sources_.size(); i++)
            if (clock_sources_[i].id == clock_id) { found = true; break; }
        if (!found) {
            fmt.clock_source_id  = clock_sources_[0].id;
            fmt.has_clock_source = true;
        }
    }

    if (!feature_units_.empty())
        fmt.feature_unit_id = find_playback_feature_unit();

    if (subslot_size == 0) {
        subslot_size = (bit_resolution + 7) / 8;
    }

    fmt.bit_depth        = bit_resolution;
    fmt.bytes_per_sample = subslot_size;
    fmt.channels         = nr_channels;

    if (subslot_size == 2) {
        fmt.format_type = UsbAudioFormatType::PCM_S16_LE;
    } else if (subslot_size == 3) {
        fmt.format_type = UsbAudioFormatType::PCM_S24_3LE;
    } else if (subslot_size == 4) {
        fmt.format_type = (bit_resolution == 24)
                          ? UsbAudioFormatType::PCM_S24_LE
                          : UsbAudioFormatType::PCM_S32_LE;
    } else {
        fmt.format_type      = UsbAudioFormatType::PCM_S24_3LE;
        fmt.bytes_per_sample = 3;
        fmt.bit_depth        = 24;
    }

    bool is_dsd_tag = (format_tag != 0x01);

    for (size_t si = 0; si < sample_rates.size(); si++) {
        int rate = sample_rates[si];
        UsbAudioFormat f = fmt;
        f.sample_rate = rate;

        if (is_dsd_tag && bit_resolution == 24 &&
            (rate == 88200 || rate == 176400 || rate == 352800))
        {
            f.is_dsd      = true;
            f.format_type = UsbAudioFormatType::DSD_DoP24;
            if      (rate == 88200)  f.name = "DSD64 (DoP24)";
            else if (rate == 176400) f.name = "DSD128 (DoP24)";
            else                     f.name = "DSD256 (DoP24)";
        } else {
            f.name = "PCM " + std::to_string(rate / 1000) + "kHz "
                     + std::to_string(bit_resolution) + "-bit";
            if (subslot_size == 4 && bit_resolution == 24) {
                f.name += " (S24_4LE)";
            }
        }

        formats_by_interface_[desc->bInterfaceNumber].push_back(f);
        LOGI("    + %s (EP=0x%02X alt=%d subslot=%d ch=%d)", f.name.c_str(),
             (int)f.endpoint.address, f.alt_setting, f.bytes_per_sample, f.channels);
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioEnhancedDriver
// ─────────────────────────────────────────────────────────────────────────────

UsbAudioEnhancedDriver::UsbAudioEnhancedDriver()
        : ring_buf_(std::make_unique<AudioRingBuffer>(4096))
{}

UsbAudioEnhancedDriver::~UsbAudioEnhancedDriver() {
    close();
}

double UsbAudioEnhancedDriver::calc_uframes_per_sec(const UsbAudioFormat& fmt) const {
    int speed = device_ ? libusb_get_device_speed(device_) : LIBUSB_SPEED_UNKNOWN;
    bool high_speed = (speed == LIBUSB_SPEED_HIGH ||
                       speed == LIBUSB_SPEED_SUPER ||
                       speed == LIBUSB_SPEED_SUPER_PLUS);
    if (speed == LIBUSB_SPEED_UNKNOWN) {
        high_speed = (uac_version_ == 2 || fmt.uac_version == 2 || fmt.sample_rate > 96000);
    }

    uint8_t bInterval = fmt.endpoint.interval;
    if (high_speed) {
        int shift = (bInterval >= 1 && bInterval <= 16) ? (bInterval - 1) : 0;
        return 8000.0 / (double)(1 << shift);
    } else {
        int interval_ms = (bInterval >= 1) ? (int)bInterval : 1;
        return 1000.0 / (double)interval_ms;
    }
}

int UsbAudioEnhancedDriver::in_flight_ms() const {
    double ufps = (uframes_per_sec_ > 0.0) ? uframes_per_sec_ : 8000.0;
    int ms = (int)((active_num_transfers_ * active_packets_per_urb_ * 1000.0) / ufps);
    return std::max(4, std::min(250, ms));
}

static void choose_urb_geometry(double uframes_per_sec, int& out_transfers, int& out_packets) {
    if (uframes_per_sec >= 4000.0) {
        // ~4 мс на URB (32 пакета @ 8 kHz uframes), 8 трансферов = 32 мс in-flight
        out_packets = std::max(16, std::min(32, (int)std::llround(uframes_per_sec * 0.004)));
        out_transfers = 8;
    } else if (uframes_per_sec >= 1500.0) {
        out_packets = 8;
        out_transfers = 8;
    } else if (uframes_per_sec >= 800.0) {
        // Full-Speed (1000/s): 8 пакетов = 8 мс на URB, 6 трансферов = 48 мс in-flight
        out_packets = 8;
        out_transfers = 6;
    } else {
        out_packets = 4;
        out_transfers = 6;
    }
}

bool UsbAudioEnhancedDriver::open(libusb_context* ctx,
                                  uint16_t vid, uint16_t pid,
                                  int fd, bool use_android_fd)
{
    ctx_ = ctx;

    if (use_android_fd && fd > 0) {
        int r = libusb_wrap_sys_device(ctx, (intptr_t)fd, &handle_);
        if (r == 0 && handle_) {
            LOGI("Opened via wrap_sys_device fd=%d", fd);
        } else {
            LOGW("wrap_sys_device failed (fd=%d r=%d), trying VID/PID", fd, r);
            handle_ = nullptr;
        }
    }

    if (!handle_) {
        LOGE("Cannot open USB device VID=0x%04X PID=0x%04X", vid, pid);
        return false;
    }

    device_ = libusb_get_device(handle_);
    // Управляем detach/attach вручную — при close() явно возвращаем snd-usb-audio
    libusb_set_auto_detach_kernel_driver(handle_, 0);

    int num_ifaces = 3;
    claimed_interfaces_.clear();
    detached_interfaces_.clear();

    libusb_config_descriptor* cfg = nullptr;
    if (libusb_get_active_config_descriptor(device_, &cfg) == 0 && cfg) {
        num_ifaces = std::min<int>((int)cfg->bNumInterfaces, 8);
        for (int i = 0; i < (int)cfg->bNumInterfaces; i++) {
            const libusb_interface& iface = cfg->interface[i];
            bool is_audio_iface = false;
            uint8_t iface_num = 0;
            for (int j = 0; j < iface.num_altsetting; j++) {
                if (iface.altsetting[j].bInterfaceClass == USB_CLASS_AUDIO) {
                    is_audio_iface = true;
                    iface_num = iface.altsetting[j].bInterfaceNumber;
                    break;
                }
            }
            if (!is_audio_iface) {
                LOGI("Skipping non-audio interface index %d (keeping HID/DFU intact)", i);
                continue;
            }
            if (libusb_kernel_driver_active(handle_, iface_num) == 1) {
                int dr = libusb_detach_kernel_driver(handle_, iface_num);
                if (dr == 0) {
                    detached_interfaces_.push_back((int)iface_num);
                    LOGI("Detached kernel driver from Audio interface %d", (int)iface_num);
                } else {
                    LOGW("Failed to detach kernel driver from Audio interface %d: %s",
                         (int)iface_num, libusb_error_name(dr));
                }
                sleep_ms(20);
            }
            int cr = libusb_claim_interface(handle_, iface_num);
            if (cr == 0) {
                claimed_interfaces_.push_back((int)iface_num);
                LOGI("Claimed Audio interface %d", (int)iface_num);
            } else {
                LOGW("Failed to claim Audio interface %d: %s",
                     (int)iface_num, libusb_error_name(cr));
            }
        }
        libusb_free_config_descriptor(cfg);
    }

    parser_.reset(new UsbAudioDescriptorParser(device_, handle_));
    if (!parser_->parse()) {
        LOGE("Descriptor parsing failed");
        close();
        return false;
    }

    uac_version_ = parser_->get_uac_version();

    available_formats_.clear();
    for (int iface_num = 0; iface_num < num_ifaces; iface_num++) {
        auto fmts = parser_->get_formats((uint8_t)iface_num);
        if (!fmts.empty()) {
            audio_interface_ = iface_num;
            available_formats_ = fmts;
            LOGI("Using audio interface %d with %zu formats", iface_num, fmts.size());
            break;
        }
    }

    if (available_formats_.empty()) {
        LOGE("No audio formats found on any interface");
        close();
        return false;
    }

    bool parse_unusable = available_formats_.empty();
    if (!parse_unusable) {
        parse_unusable = true;
        for (const auto& f : available_formats_) {
            if (f.endpoint.max_packet_size > 0 && f.sample_rate > 0 && !f.is_dsd) {
                parse_unusable = false;
                break;
            }
        }
    }
    if (parse_unusable && vid == 0x2fc6 && pid == 0xf06a) {
        LOGI("Moondrop Dawn Pro: parse unusable — applying known format table");

        UsbAudioFormat base = available_formats_[0];
        if (base.endpoint.address == 0) {
            base.endpoint.address = 0x01;
            base.endpoint.max_packet_size = 776;
            base.endpoint.interval = 1;
        }
        if (!base.has_feedback || base.feedback_endpoint.address == 0) {
            base.has_feedback = true;
            base.feedback_endpoint.address = 0x81;
            base.feedback_endpoint.max_packet_size = 4;
            base.feedback_endpoint.interval = 1;
        }
        audio_interface_ = 1;

        auto make = [&](int rate, int alt, int bits, UsbAudioFormatType type,
                        int bps, bool dsd, const char* name) -> UsbAudioFormat {
            UsbAudioFormat f = base;
            f.sample_rate = rate;
            f.alt_setting = alt;
            f.bit_depth = bits;
            f.format_type = type;
            f.bytes_per_sample = bps;
            f.is_dsd = dsd;
            f.name = name;
            f.uac_version = base.uac_version ? base.uac_version : 2;
            return f;
        };

        available_formats_.clear();
        static const int kPcmRates[] = {
                44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000
        };
        for (int rate : kPcmRates) {
            int alt, bits, bps;
            UsbAudioFormatType type;
            if (rate <= 96000) {
                alt = (rate <= 48000) ? 1 : 2;
                if (alt == 1) { bits = 16; bps = 2; type = UsbAudioFormatType::PCM_S16_LE; }
                else          { bits = 24; bps = 3; type = UsbAudioFormatType::PCM_S24_3LE; }
            } else {
                alt = 3; bits = 32; bps = 4; type = UsbAudioFormatType::PCM_S32_LE;
            }
            char name[48];
            snprintf(name, sizeof(name), "PCM %gkHz %d-bit", rate / 1000.0, bits);
            available_formats_.push_back(make(rate, alt, bits, type, bps, false, name));
        }
        for (int rate : {44100, 48000, 88200, 96000}) {
            char n24[48];
            snprintf(n24, sizeof(n24), "PCM %gkHz 24-bit", rate / 1000.0);
            available_formats_.push_back(
                    make(rate, 2, 24, UsbAudioFormatType::PCM_S24_3LE, 3, false, n24));
        }
        for (int rate : {44100, 48000, 88200, 96000, 176400, 192000}) {
            char n32[48];
            snprintf(n32, sizeof(n32), "PCM %gkHz 32-bit", rate / 1000.0);
            available_formats_.push_back(
                    make(rate, 3, 32, UsbAudioFormatType::PCM_S32_LE, 4, false, n32));
        }
        available_formats_.push_back(make(88200,  4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD64 (DoP)"));
        available_formats_.push_back(make(176400, 4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD128 (DoP)"));
        available_formats_.push_back(make(352800, 4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD256 (DoP)"));
    }

    feature_unit_id_ = parser_->find_playback_feature_unit();
    ac_interface_    = parser_->get_ac_interface();
    if (feature_unit_id_ == 0 && !parser_->get_feature_units().empty()) {
        feature_unit_id_ = parser_->get_feature_units()[0].id;
    }

    current_format_ = available_formats_[0];
    uframes_per_sec_ = calc_uframes_per_sec(current_format_);
    active_alt_setting_ = -1;
    format_configured_  = false;

    LOGI("USB Audio ready: UAC%d, %zu format(s), feature_unit=%d (AC iface %d)",
         uac_version_, available_formats_.size(), (int)feature_unit_id_, ac_interface_);
    return true;
}

void UsbAudioEnhancedDriver::close() {
    if (running_.load()) stop();

    free_transfers();
    free_feedback();

    if (handle_) {
        if (format_configured_ && !claimed_interfaces_.empty()) {
            libusb_set_interface_alt_setting(handle_, audio_interface_, 0);
            sleep_ms(30);
        }
        if (hw_muted_.load()) set_hw_mute(false);
        for (int iface_num : claimed_interfaces_) {
            libusb_release_interface(handle_, iface_num);
        }
        claimed_interfaces_.clear();

        // Возвращаем интерфейсы ядру Linux (snd-usb-audio), чтобы другие
        // приложения (YouTube Music и т.д.) сразу получили звук без переподключения
        for (int iface_num : detached_interfaces_) {
            int ar = libusb_attach_kernel_driver(handle_, iface_num);
            LOGI("Re-attached kernel driver on Audio interface %d: %s",
                 iface_num, libusb_error_name(ar));
        }
        detached_interfaces_.clear();

        libusb_close(handle_);
        handle_ = nullptr;
    }
    device_ = nullptr;
    parser_.reset();

    active_alt_setting_ = -1;
    format_configured_  = false;
}

static int sample_rate_family(int rate) {
    while (rate > 50000) rate /= 2;
    return (abs(rate - 44100) < abs(rate - 48000)) ? 44100 : 48000;
}

const UsbAudioFormat* UsbAudioEnhancedDriver::find_best_format(
        int sample_rate, int bit_depth, bool want_dsd) const
{
    if (available_formats_.empty()) return nullptr;

    for (const auto& f : available_formats_) {
        if (f.sample_rate == sample_rate && f.bit_depth == bit_depth && f.is_dsd == want_dsd)
            return &f;
    }

    for (const auto& f : available_formats_) {
        if (f.sample_rate == sample_rate && f.is_dsd == want_dsd) {
            LOGI("find_best_format: using %s (bit depth %d→%d, rate exact)",
                 f.name.c_str(), bit_depth, f.bit_depth);
            return &f;
        }
    }

    auto score = [&](const UsbAudioFormat& f) -> float {
        float ratio = (float)f.sample_rate / (float)sample_rate;
        float penalty = (ratio >= 1.0f)
                        ? (ratio - 1.0f)
                        : (1.0f / ratio - 1.0f) * 1.2f;
        float s = -penalty * 10.0f;
        if (f.bit_depth == bit_depth) s += 2.0f;
        else if (f.bit_depth > bit_depth) s += 1.0f;
        return s;
    };

    int src_family = sample_rate_family(sample_rate);

    const UsbAudioFormat* best = nullptr;
    float best_score = -1e9f;
    for (const auto& f : available_formats_) {
        if (f.is_dsd != want_dsd) continue;
        if (sample_rate_family(f.sample_rate) != src_family) continue;
        float s = score(f);
        if (s > best_score) { best_score = s; best = &f; }
    }
    if (best) {
        LOGI("find_best_format: same family → %s (src %d Hz %d-bit)",
             best->name.c_str(), sample_rate, bit_depth);
        return best;
    }

    best = nullptr; best_score = -1e9f;
    for (const auto& f : available_formats_) {
        if (f.is_dsd != want_dsd) continue;
        float s = score(f);
        if (s > best_score) { best_score = s; best = &f; }
    }
    if (best) {
        LOGW("find_best_format: cross-family fallback → %s (src %d Hz %d-bit, family %d→%d)",
             best->name.c_str(), sample_rate, bit_depth,
             src_family, sample_rate_family(best->sample_rate));
        return best;
    }

    for (const auto& f : available_formats_) {
        if (!f.is_dsd) {
            LOGW("find_best_format: last resort fallback to %s", f.name.c_str());
            return &f;
        }
    }
    return nullptr;
}

bool UsbAudioEnhancedDriver::set_audio_format(const UsbAudioFormat& fmt) {
    bool valid = false;
    for (size_t i = 0; i < available_formats_.size(); i++) {
        const UsbAudioFormat& f = available_formats_[i];
        if (f.sample_rate == fmt.sample_rate &&
            f.alt_setting == fmt.alt_setting  &&
            f.is_dsd      == fmt.is_dsd)
        { valid = true; break; }
    }
    if (!valid) {
        LOGE("set_audio_format: %s not in available list", fmt.name.c_str());
        return false;
    }

    const bool alt_already_active = format_configured_ &&
                                    active_alt_setting_ == fmt.alt_setting;
    const int  previous_rate      = current_format_.sample_rate;

    current_format_ = fmt;
    LOGI("set_audio_format: %s (alt=%d)", fmt.name.c_str(), fmt.alt_setting);

    // ── ШАГ 1: На UAC2 (Focusrite Scarlett, FiiO BTR15) сначала сбрасываем в alt 0,
    // программируем частоту Clock Source, и затем открываем рабочий alt_setting!
    // Многие UAC2 интерфейсы (особенно Scarlett 4th Gen) запрещают менять частоту
    // Clock Source или игнорируют новый bSubslotSize, если стрим-интерфейс не сброшен.
    if (alt_already_active) {
        LOGI("  alt %d already active — keeping alt setting", fmt.alt_setting);
    } else {
        bool switched_directly = false;
        if (kDirectAltSwitch && format_configured_ && active_alt_setting_ > 0) {
            int r = libusb_set_interface_alt_setting(handle_, audio_interface_, fmt.alt_setting);
            if (r >= 0) {
                switched_directly = true;
                sleep_ms(30);
            }
        }

        if (!switched_directly) {
            int r = libusb_set_interface_alt_setting(handle_, audio_interface_, 0);
            if (r < 0) {
                LOGW("  alt 0 reset warning: %s", libusb_error_name(r));
            } else {
                LOGI("  alt 0 reset OK");
            }
            sleep_ms(25);

            // Очищаем возможный HALT на эндпоинте, чтобы XMOS/Scarlett сбросили FIFO выравнивания байтов!
            if (fmt.endpoint.address != 0) {
                libusb_clear_halt(handle_, fmt.endpoint.address);
            }

            r = libusb_set_interface_alt_setting(handle_, audio_interface_, fmt.alt_setting);
            if (r < 0) {
                LOGE("  alt %d activate failed: %s", fmt.alt_setting, libusb_error_name(r));
                return false;
            }
            LOGI("  alt %d activated OK", fmt.alt_setting);
            sleep_ms(35);
        }
    }

    // ── ШАГ 2: Установка частоты дискретизации ────────────────────────────────
    auto apply_rate = [&]() -> bool {
        if (uac_version_ == 2 && fmt.has_clock_source)
            return set_sample_rate_uac2(fmt.sample_rate, fmt.clock_source_id);
        return set_sample_rate_uac1(fmt.sample_rate);
    };

    if (!alt_already_active || previous_rate != fmt.sample_rate) {
        bool ok = apply_rate();

        // Некоторые UAC2-цапы (в т.ч. двойной CS43198) игнорируют SET_CUR
        // Clock Source, пока рабочий alt setting активен. Fallback:
        // alt 0 → SET_CUR → alt N.
        if (!ok && alt_already_active && fmt.alt_setting > 0) {
            LOGW("  SET_CUR rejected while alt %d active — retrying via alt 0",
                 fmt.alt_setting);
            int r = libusb_set_interface_alt_setting(handle_, audio_interface_, 0);
            if (r < 0) LOGW("  fallback alt 0 reset warning: %s", libusb_error_name(r));
            sleep_ms(25);

            if (fmt.endpoint.address != 0) {
                libusb_clear_halt(handle_, fmt.endpoint.address);
            }

            ok = apply_rate();

            r = libusb_set_interface_alt_setting(handle_, audio_interface_, fmt.alt_setting);
            if (r < 0) {
                LOGE("  fallback re-activate alt %d failed: %s",
                     fmt.alt_setting, libusb_error_name(r));
                return false;
            }
            LOGI("  fallback alt %d re-activated OK", fmt.alt_setting);
            sleep_ms(35);
        }

        if (!ok) {
            LOGW("  Sample rate SET_CUR failed — device may use internal/locked clock");
        } else {
            LOGI("  Sample rate set to %d Hz", fmt.sample_rate);
        }
        sleep_ms(35);
    } else {
        LOGI("  Sample rate already %d Hz — skipping SET_CUR", fmt.sample_rate);
    }

    active_alt_setting_ = fmt.alt_setting;
    format_configured_  = true;

    uframes_per_sec_ = calc_uframes_per_sec(fmt);
    actual_samples_per_uframe_.store((double)fmt.sample_rate / uframes_per_sec_,
                                     std::memory_order_relaxed);
    sample_accumulator_ = 0.0;

    LOGI("  Ready: %d Hz / %d-bit / %dch / %.0f uframes/s / %s",
         fmt.sample_rate, fmt.bit_depth, fmt.channels, uframes_per_sec_,
         fmt.is_dsd ? "DSD/DoP" : "PCM");
    return true;
}

bool UsbAudioEnhancedDriver::set_sample_rate_uac1(int sample_rate) {
    uint8_t data3[3] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF)
    };
    uint8_t data4[4] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF),
            (uint8_t)((sample_rate >> 24) & 0xFF)
    };

    {
        const uint16_t idx[] = {0x0500, 0x0300, 0x0100};
        for (uint16_t wIndex : idx) {
            int r = libusb_control_transfer(handle_,
                                            0x21, UAC1_SET_CUR, 0x0100, wIndex, data4, 4, 250);
            if (r == 4) {
                LOGI("  UAC1 SET_CUR OK (iface 0x21, 4-byte, idx=0x%04X)", (int)wIndex);
                return true;
            }
        }
    }

    const uint16_t eps[] = {
            (uint16_t)current_format_.endpoint.address,
            0x0100, 0x0101, 0x0500, 0x0300, 0x0200
    };
    for (uint16_t ep : eps) {
        if (ep == 0) continue;
        int r = libusb_control_transfer(handle_,
                                        0x22, UAC1_SET_CUR, 0x0100, ep, data3, 3, 250);
        if (r == 3) {
            LOGI("  UAC1 SET_CUR OK (ep 0x22, 3-byte, idx=0x%04X)", (int)ep);
            return true;
        }
    }
    LOGW("  UAC1 SET_CUR failed on all variants");
    return false;
}

bool UsbAudioEnhancedDriver::set_sample_rate_uac2(int sample_rate, uint8_t clock_id) {
    uint8_t data[4] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF),
            (uint8_t)((sample_rate >> 24) & 0xFF)
    };

    // Пробуем и реальный ac_interface_, и 0x00 (некоторые XMOS/Scarlett ждут 0 в младшем байте wIndex)
    const uint8_t try_ifs[] = { (uint8_t)ac_interface_, 0 };
    for (uint8_t ac_if : try_ifs) {
        int r = libusb_control_transfer(handle_,
                                        0x21, UAC2_CS_CUR, 0x0100,
                                        (uint16_t)((clock_id << 8) | ac_if),
                                        data, 4, 300);
        if (r == 4) {
            LOGI("  UAC2 Clock Source SET_CUR OK (clock_id=%d, ac_if=%d)", (int)clock_id, (int)ac_if);
            return true;
        }
    }
    LOGW("  UAC2 SET_CUR failed, trying UAC1 fallback");
    return set_sample_rate_uac1(sample_rate);
}

void UsbAudioEnhancedDriver::free_transfers() {
    for (size_t i = 0; i < transfers_.size(); i++) {
        if (transfers_[i]) libusb_free_transfer(transfers_[i]);
    }
    transfers_.clear();

    for (size_t i = 0; i < dma_buffers_.size(); i++) {
        if (dma_buffers_[i] && handle_) {
            libusb_dev_mem_free(handle_, dma_buffers_[i], dma_buffer_sizes_[i]);
        }
    }
    dma_buffers_.clear();
    dma_buffer_sizes_.clear();
    buffers_.clear();
}

void UsbAudioEnhancedDriver::free_feedback() {
    if (feedback_transfer_) {
        libusb_free_transfer(feedback_transfer_);
        feedback_transfer_ = nullptr;
    }
    feedback_buffer_.clear();
}

bool UsbAudioEnhancedDriver::setup_transfers() {
    free_transfers();

    if (!handle_) {
        LOGE("setup_transfers: handle_ is NULL — cannot fill ISO transfers");
        return false;
    }

    {
        const int sr  = (current_format_.sample_rate > 0) ? current_format_.sample_rate : 44100;
        const int bps = (current_format_.bytes_per_sample > 0) ? current_format_.bytes_per_sample : 2;
        const int ch  = (current_format_.channels > 0) ? current_format_.channels : 2;
        const size_t dev_frame = (size_t)bps * (size_t)ch;
        const uint64_t raw64 = (uint64_t)sr * (uint64_t)dev_frame * (uint64_t)buffer_ms_ / 1000ULL;
        const size_t raw = (size_t)std::min<uint64_t>(raw64, 64ULL * 1024ULL * 1024ULL);
        // Кратность размеру фрейма: иначе S24_3LE (2ch = 6 байт) сдвигается
        // на границе кольца → перепутанные L/R или белый шум.
        const size_t block = dev_frame * 512;
        const size_t ring_sz = ((raw + block - 1) / block) * block;
        ring_buf_ = std::make_unique<AudioRingBuffer>(ring_sz);
        LOGI("setup_transfers: ring buffer = %zu bytes (%d ms @ %d Hz/%d-bit/%dch)",
             ring_sz, buffer_ms_, sr, bps * 8, ch);
    }

    if (current_format_.endpoint.address == 0) {
        LOGE("setup_transfers: no OUT endpoint configured");
        return false;
    }

    const int ch        = (current_format_.channels > 0) ? current_format_.channels : 2;
    const int dev_frame = current_format_.bytes_per_sample * ch;
    const int sr        = current_format_.sample_rate;
    int ep_max          = (int)current_format_.endpoint.max_packet_size;
    const int max_pkt   = (ep_max > 0)
                          ? (ep_max * 2 < MAX_ISO_PACKET_SZ ? ep_max * 2 : MAX_ISO_PACKET_SZ)
                          : MAX_ISO_PACKET_SZ;

    uframes_per_sec_ = calc_uframes_per_sec(current_format_);
    choose_urb_geometry(uframes_per_sec_, active_num_transfers_, active_packets_per_urb_);
    double s_per_u   = (double)sr / uframes_per_sec_;
    actual_samples_per_uframe_.store(s_per_u, std::memory_order_relaxed);
    sample_accumulator_ = 0.0;

    const int total_buf_sz = max_pkt * active_packets_per_urb_;

    transfers_.resize(active_num_transfers_, nullptr);
    buffers_.resize(active_num_transfers_);
    dma_buffers_.assign(active_num_transfers_, nullptr);
    dma_buffer_sizes_.assign(active_num_transfers_, (size_t)total_buf_sz);

    int dma_allocated_count = 0;

    for (int i = 0; i < active_num_transfers_; i++) {
        uint8_t* raw_buf = libusb_dev_mem_alloc(handle_, (size_t)total_buf_sz);
        if (raw_buf) {
            dma_buffers_[i] = raw_buf;
            std::memset(raw_buf, 0, (size_t)total_buf_sz);
            dma_allocated_count++;
        } else {
            buffers_[i].assign((size_t)total_buf_sz, 0);
            raw_buf = buffers_[i].data();
        }

        transfers_[i] = libusb_alloc_transfer(active_packets_per_urb_);
        if (!transfers_[i]) {
            LOGE("libusb_alloc_transfer failed at index %d", i);
            return false;
        }

        libusb_fill_iso_transfer(
                transfers_[i], handle_,
                current_format_.endpoint.address,
                raw_buf, total_buf_sz,
                active_packets_per_urb_,
                transfer_callback, this,
                5000);

        size_t offset = 0;
        for (int p = 0; p < active_packets_per_urb_; p++) {
            sample_accumulator_ += s_per_u;
            int num_s = (int)sample_accumulator_;
            sample_accumulator_ -= (double)num_s;

            int pkt = num_s * dev_frame;
            if (pkt > max_pkt) pkt = max_pkt;
            if (pkt < dev_frame) pkt = dev_frame;
            pkt = (pkt / dev_frame) * dev_frame;

            transfers_[i]->iso_packet_desc[p].length = (unsigned)pkt;
            offset += (size_t)pkt;
        }

        write_silence(raw_buf, offset);
    }
    LOGI("setup_transfers: OK (%d transfers x %d iso packets, in-flight=%d ms, dma_bufs=%d/%d)",
         active_num_transfers_, active_packets_per_urb_, in_flight_ms(),
         dma_allocated_count, active_num_transfers_);
    return true;
}

bool UsbAudioEnhancedDriver::setup_feedback() {
    free_feedback();

    if (!current_format_.has_feedback || current_format_.feedback_endpoint.address == 0) {
        LOGI("setup_feedback: no feedback endpoint");
        return true;
    }

    feedback_buffer_.assign(4, 0);
    feedback_transfer_ = libusb_alloc_transfer(1);
    if (!feedback_transfer_) return false;

    libusb_fill_iso_transfer(
            feedback_transfer_, handle_,
            current_format_.feedback_endpoint.address,
            feedback_buffer_.data(), 4,
            1, feedback_callback, this, 1000);

    libusb_set_iso_packet_lengths(feedback_transfer_, 4);

    LOGI("setup_feedback: EP=0x%02X", (int)current_format_.feedback_endpoint.address);
    return true;
}

void UsbAudioEnhancedDriver::process_feedback_data(const uint8_t* data, int fb_len) {
    if (fb_len < 3) return;

    uint32_t raw = 0;
    for (int i = 0; i < fb_len && i < 4; i++) {
        raw |= ((uint32_t)data[i] << (i * 8));
    }

    double s_per_u;
    if (fb_len == 3) {
        double samples_per_ms = (double)raw / 16384.0;
        s_per_u = samples_per_ms / (uframes_per_sec_ / 1000.0);
    } else {
        s_per_u = (double)raw / 65536.0;
    }

    double expected = (double)current_format_.sample_rate / uframes_per_sec_;
    if (s_per_u >= expected * 0.90 && s_per_u <= expected * 1.10) {
        actual_samples_per_uframe_.store(s_per_u, std::memory_order_relaxed);
    }
}

void UsbAudioEnhancedDriver::start() {
    if (running_.load()) return;

    if (event_thread_.joinable()) {
        stop_requested_.store(true, std::memory_order_release);
        event_thread_.join();
    }

    running_        = true;
    stop_requested_ = false;
    underrun_count_ = 0;
    muted_.store(false, std::memory_order_relaxed);
    seek_interrupt_.store(false, std::memory_order_release); // Гарантируем прием данных
    flush_pending_.store(false, std::memory_order_release);
    discard_pending_.store(false, std::memory_order_release);

    {
        int fade_samples = current_format_.sample_rate / 20;
        if (fade_samples < 2048) fade_samples = 2048;
        fade_in_remaining_.store(fade_samples, std::memory_order_relaxed);
        fade_in_total_.store(fade_samples, std::memory_order_relaxed);
    }
    fade_out_remaining_.store(0, std::memory_order_relaxed);
    fade_out_total_.store(0, std::memory_order_relaxed);

    arm_prebuffer(prebuffer_ms_);
    underrun_episode_ = false;
    audible_.store(false, std::memory_order_relaxed);
    active_transfers_.store(0, std::memory_order_relaxed);

    LOGI("start: submitting ISO pipeline...");

    libusb_context* ctx_local = ctx_;
    event_thread_ = std::thread([this, ctx_local]() {
        pthread_setname_np(pthread_self(), "UsbIsoEvent");

        struct sched_param sp{};
        sp.sched_priority = 70;
        if (pthread_setschedparam(pthread_self(), SCHED_FIFO, &sp) == 0) {
            LOGI("event_thread: SCHED_FIFO prio=70");
        } else {
            if (setpriority(PRIO_PROCESS, 0, -19) == 0)
                LOGI("event_thread: nice=-19");
            else
                LOGW("event_thread: setpriority failed");
        }

        struct timeval tv = {0, 15000};
        while (!stop_requested_.load(std::memory_order_relaxed)) {
            libusb_handle_events_timeout(ctx_local, &tv);
        }
    });

    if (feedback_transfer_) {
        int r = libusb_submit_transfer(feedback_transfer_);
        if (r < 0) {
            LOGW("  feedback submit: %s", libusb_error_name(r));
        } else {
            active_transfers_.fetch_add(1, std::memory_order_relaxed);
            LOGI("  feedback transfer submitted");
        }
    }

    int submitted = 0;
    for (size_t i = 0; i < transfers_.size(); i++) {
        if (!transfers_[i] || !transfers_[i]->dev_handle) {
            LOGE("start: transfers_[%zu] invalid — aborting", i);
            stop_requested_.store(true, std::memory_order_release);
            for (size_t j = 0; j < i; j++) {
                if (transfers_[j]) libusb_cancel_transfer(transfers_[j]);
            }
            if (feedback_transfer_) libusb_cancel_transfer(feedback_transfer_);
            if (event_thread_.joinable()) event_thread_.join();
            running_ = false;
            return;
        }

        int r = libusb_submit_transfer(transfers_[i]);
        if (r < 0) {
            LOGE("  transfer[%zu] submit failed: %s", i, libusb_error_name(r));
            stop_requested_.store(true, std::memory_order_release);
            for (size_t j = 0; j < i; j++) {
                if (transfers_[j]) libusb_cancel_transfer(transfers_[j]);
            }
            if (feedback_transfer_) libusb_cancel_transfer(feedback_transfer_);
            if (event_thread_.joinable()) event_thread_.join();
            running_ = false;
            return;
        }
        active_transfers_.fetch_add(1, std::memory_order_relaxed);
        submitted++;
    }
    LOGI("  %d audio transfers submitted", submitted);
}

void UsbAudioEnhancedDriver::arm_settle(int ms) {
    if (ms <= 0) {
        settle_until_ns_.store(0, std::memory_order_release);
        return;
    }
    settle_until_ns_.store(mono_ns() + (int64_t)ms * 1000000LL, std::memory_order_release);
    LOGI("arm_settle: holding digital silence for %d ms (DAC relock after format change)", ms);
}

void UsbAudioEnhancedDriver::mute() {
    if (!running_.load(std::memory_order_relaxed)) {
        LOGW("mute: not running, nothing to mute");
        return;
    }
    if (muted_.load(std::memory_order_relaxed)) {
        return;
    }

    int fade_samples = current_format_.sample_rate / 40;
    if (fade_samples < 1024) fade_samples = 1024;

    const int    ch          = std::max(1, current_format_.channels);
    const size_t frame_bytes = (size_t)std::max(1, current_format_.bytes_per_sample) * (size_t)ch;
    const size_t ring_frames = ring_buf_ ? ring_buf_->size() / frame_bytes : 0;
    const int    ring_ms     = current_format_.sample_rate > 0
                               ? (int)(ring_frames * 1000 / (size_t)current_format_.sample_rate) : 0;
    if ((size_t)fade_samples + 64 > ring_frames) {
        const int shortened = (int)std::max<size_t>(64, ring_frames * 3 / 4);
        LOGW("mute: ring has only %d ms (%zu frames) < fade %d — shortening fade to %d",
             ring_ms, ring_frames, fade_samples, shortened);
        fade_samples = shortened;
    }

    fade_out_remaining_.store(fade_samples, std::memory_order_relaxed);
    fade_out_total_.store(fade_samples, std::memory_order_relaxed);
    muted_.store(true, std::memory_order_release);
    seek_interrupt_.store(true, std::memory_order_release);
    write_cv_.notify_all();

    LOGI("mute: fading to silence over %d samples (ring %d ms), ISO pipeline stays alive",
         fade_samples, ring_ms);
}

bool UsbAudioEnhancedDriver::unmute() {
    if (!running_.load(std::memory_order_relaxed)) {
        LOGW("unmute: not running — starting driver");
        start();
        return running_.load(std::memory_order_relaxed);
    }

    const int max_wait = 40 + in_flight_ms();
    int waited_ms = 0;
    for (; waited_ms < max_wait; ++waited_ms) {
        if (fade_out_remaining_.load(std::memory_order_relaxed) <= 0) break;
        sleep_ms(1);
    }

    if (ring_buf_) {
        if (active_transfers_.load(std::memory_order_acquire) > 0 &&
            !stop_requested_.load(std::memory_order_acquire)) {
            discard_pending_.store(true, std::memory_order_release);
            const int flush_wait_ms = std::max(150, in_flight_ms() + 80);
            for (int w = 0; w < flush_wait_ms; ++w) {
                if (!discard_pending_.load(std::memory_order_acquire) ||
                    !running_.load(std::memory_order_acquire) ||
                    stop_requested_.load(std::memory_order_acquire)) {
                    break;
                }
                sleep_ms(1);
            }
            if (discard_pending_.load(std::memory_order_acquire)) {
                if (active_transfers_.load(std::memory_order_acquire) == 0) {
                    discard_pending_.store(false, std::memory_order_release);
                    ring_buf_->reset();
                } else {
                    LOGW("unmute: timed out waiting for transfer callback to flush ring buffer — forcing pipe restart");
                    return false;
                }
            }
        } else {
            ring_buf_->reset();
        }
    }

    fade_out_remaining_.store(0, std::memory_order_relaxed);
    fade_out_total_.store(0, std::memory_order_relaxed);

    seek_interrupt_.store(false, std::memory_order_release); // <-- Важно!
    flush_pending_.store(false, std::memory_order_release);
    audible_.store(false, std::memory_order_relaxed);
    muted_.store(false, std::memory_order_release);

    int fade_samples = current_format_.sample_rate / 20;
    if (fade_samples < 2048) fade_samples = 2048;
    fade_in_remaining_.store(fade_samples, std::memory_order_relaxed);
    fade_in_total_.store(fade_samples, std::memory_order_relaxed);

    arm_prebuffer(std::max(20, prebuffer_ms_ > 40 ? prebuffer_ms_ : 20));

    LOGI("unmute: ready for new audio, ISO pipeline active");
    return true;
}

void UsbAudioEnhancedDriver::drain_and_mute() {
    if (!running_.load(std::memory_order_relaxed) || !ring_buf_) return;

    const int    ch          = std::max(1, current_format_.channels);
    const size_t frame_bytes = (size_t)std::max(1, current_format_.bytes_per_sample) * (size_t)ch;
    const int    sr          = std::max(8000, current_format_.sample_rate);
    const size_t fade_bytes  = (size_t)(sr / 35) * frame_bytes;

    int waited_ms = 0;
    const int max_wait_ms = buffer_ms_ + 500;
    while (running_.load(std::memory_order_relaxed) &&
           !stop_requested_.load(std::memory_order_relaxed) &&
           !seek_interrupt_.load(std::memory_order_relaxed) &&
           ring_buf_->size() > fade_bytes &&
           waited_ms < max_wait_ms) {
        sleep_ms(5);
        waited_ms += 5;
    }

    LOGI("drain_and_mute: drained in %d ms, muting now", waited_ms);
    mute();
}

void UsbAudioEnhancedDriver::stop() {
    std::lock_guard<std::mutex> stop_lock(stop_mutex_);

    if (!running_.load(std::memory_order_acquire)) {
        return;
    }

    LOGI("stop: starting fade-out + cancelling transfers...");

    running_.store(false, std::memory_order_release);
    seek_interrupt_.store(true, std::memory_order_release);
    write_cv_.notify_all();
    const bool already_muted = muted_.exchange(true, std::memory_order_acq_rel);

    if (!already_muted) {
        int fade_samples = current_format_.sample_rate / 40;
        if (fade_samples < 1024) fade_samples = 1024;
        fade_out_remaining_.store(fade_samples, std::memory_order_relaxed);
        fade_out_total_.store(fade_samples, std::memory_order_relaxed);

        if (event_thread_.joinable()) {
            int fade_ms = (current_format_.sample_rate > 0)
                          ? (fade_samples * 1000) / current_format_.sample_rate
                          : 25;
            sleep_ms(fade_ms + in_flight_ms() + 6);
        }
    } else {
        sleep_ms(in_flight_ms());
    }

    // Аппаратный UAC MUTE здесь НЕ ставим: stop() вызывается при смене трека,
    // а на следующем старте openLibUsb()/ensure_hw_unmuted_and_unity() может не
    // успеть снять его (особенно на UAC2-донглах с двойным CS43198) — ЦАП
    // остаётся замьюченным на весь трек. Цифровой fade-out уже гарантирует
    // тишину без щелчка.

    // Сначала останавливаем event_thread_ и отменяем ISO-трансферы, чтобы
    // никакие Control-трансферы не конкурировали с ним за события libusb.
    stop_requested_.store(true, std::memory_order_release);

    for (auto* t : transfers_) {
        if (t) libusb_cancel_transfer(t);
    }
    if (feedback_transfer_) {
        libusb_cancel_transfer(feedback_transfer_);
    }

    if (event_thread_.joinable()) {
        event_thread_.join();
    }

    if (ctx_) {
        const int64_t deadline = mono_ns() + 300000000LL;
        struct timeval tv = {0, 5000};
        while (active_transfers_.load(std::memory_order_acquire) > 0 && mono_ns() < deadline) {
            libusb_handle_events_timeout(ctx_, &tv);
        }
        active_transfers_.store(0, std::memory_order_relaxed);
    }

    settle_until_ns_.store(0, std::memory_order_relaxed);
    seek_interrupt_.store(false, std::memory_order_relaxed);
    flush_pending_.store(false, std::memory_order_relaxed);
    discard_pending_.store(false, std::memory_order_relaxed);
    muted_.store(false, std::memory_order_relaxed);

    fade_in_remaining_.store(0, std::memory_order_relaxed);
    fade_in_total_.store(0, std::memory_order_relaxed);
    fade_out_remaining_.store(0, std::memory_order_relaxed);
    fade_out_total_.store(0, std::memory_order_relaxed);
    if (ring_buf_ && active_transfers_.load(std::memory_order_acquire) == 0) {
        ring_buf_->reset();
    }
}

size_t UsbAudioEnhancedDriver::push_audio(const uint8_t* data, size_t size) {
    if (!data || size == 0 || !ring_buf_) return 0;
    return ring_buf_->write(data, size);
}

ssize_t UsbAudioEnhancedDriver::push_audio_blocking(const uint8_t* data, size_t size) {
    if (!data || size == 0 || !ring_buf_) return 0;

    size_t written = 0;
    const int wait_ms = std::max(4, std::min(12, buffer_ms_ / 16));

    while (written < size) {
        if (stop_requested_.load(std::memory_order_relaxed) ||
            !running_.load(std::memory_order_relaxed)) {
            return -1;
        }

        if (seek_interrupt_.load(std::memory_order_acquire)) {
            return (ssize_t)size;
        }

        size_t pushed = ring_buf_->write(data + written, size - written);
        written += pushed;

        if (written < size) {
            std::unique_lock<std::mutex> lk(write_mutex_);
            write_cv_.wait_for(lk, std::chrono::milliseconds(wait_ms), [this]() {
                return stop_requested_.load(std::memory_order_acquire) ||
                       !running_.load(std::memory_order_acquire) ||
                       seek_interrupt_.load(std::memory_order_acquire);
            });
        }
    }

    return (ssize_t)written;
}

void UsbAudioEnhancedDriver::write_silence(uint8_t* buf, size_t len) {
    const int bps = current_format_.bytes_per_sample;
    if (!kSilenceDither || bps < 2 || bps > 4 || current_format_.is_dsd) {
        std::memset(buf, 0, len);
        return;
    }
    uint32_t x = dither_state_;
    const size_t samples = len / (size_t)bps;
    for (size_t i = 0; i < samples; ++i) {
        x ^= x << 13; x ^= x >> 17; x ^= x << 5;
        const int32_t v = (int32_t)(x & 1u) - (int32_t)((x >> 1) & 1u);
        uint8_t* p = buf + i * (size_t)bps;
        if (bps == 2) {
            const int16_t s = (int16_t)v;
            std::memcpy(p, &s, 2);
        } else if (bps == 3) {
            p[0] = (uint8_t)(v & 0xFF);
            p[1] = (uint8_t)((v >> 8) & 0xFF);
            p[2] = (uint8_t)((v >> 16) & 0xFF);
        } else {
            const int32_t s = v * 256;
            std::memcpy(p, &s, 4);
        }
    }
    if (len > samples * (size_t)bps) {
        std::memset(buf + samples * (size_t)bps, 0, len - samples * (size_t)bps);
    }
    dither_state_ = x;
}

void UsbAudioEnhancedDriver::fill_transfer_buffer(uint8_t* buf, size_t len) {
    if (!buf || len == 0) return;

    const int ch    = std::max(1, current_format_.channels);
    const int bps   = std::max(1, current_format_.bytes_per_sample);
    const int frame = bps * ch;

    len = (len / (size_t)frame) * (size_t)frame;
    if (len == 0) return;

    if (discard_pending_.exchange(false, std::memory_order_acq_rel)) {
        audible_.store(false, std::memory_order_relaxed);
        ring_buf_->discard_all();
        write_silence(buf, len);
        return;
    }

    {
        const int64_t until = settle_until_ns_.load(std::memory_order_acquire);
        if (until != 0) {
            if (mono_ns() < until) {
                if (flush_pending_.exchange(false, std::memory_order_acq_rel)) {
                    seek_interrupt_.store(false, std::memory_order_release);
                    ring_buf_->discard_all();
                }
                write_silence(buf, len);
                return;
            }
            settle_until_ns_.store(0, std::memory_order_release);
        }
    }

    if (flush_pending_.load(std::memory_order_acquire)) {
        flush_pending_.store(false,  std::memory_order_release);
        seek_interrupt_.store(false, std::memory_order_release);

        if (!audible_.exchange(false, std::memory_order_relaxed)) {
            ring_buf_->discard_all();
            write_silence(buf, len);
            return;
        }

        size_t got = ring_buf_->read(buf, len);
        if (got < len) write_silence(buf + got, len - got);

        const int frames = (int)(got / (size_t)frame);
        if (frames > 0) {
            const float inv_frames = 1.0f / (float)frames;
            for (int i = 0; i < frames; ++i) {
                float scale = smooth_fade_out_gain((float)i * inv_frames);
                scale_frame_samples(buf + (size_t)i * frame, bps, ch, scale);
            }
        }

        ring_buf_->discard_all();
        return;
    }

    if (muted_.load(std::memory_order_relaxed)) {
        int fo_left = fade_out_remaining_.load(std::memory_order_relaxed);
        if (fo_left == 0) {
            audible_.store(false, std::memory_order_relaxed);
            write_silence(buf, len);
            return;
        }
    }

    size_t prebuf = prebuffer_threshold_bytes_.load(std::memory_order_relaxed);
    if (prebuf > 0) {
        if (ring_buf_->size() < prebuf) {
            write_silence(buf, len);
            return;
        }
        prebuffer_threshold_bytes_.store(0, std::memory_order_relaxed);
    }

    size_t got = ring_buf_->read(buf, len);
    if (got < len) {
        write_silence(buf + got, len - got);
        underrun_count_.fetch_add(1, std::memory_order_relaxed);
        if (!underrun_episode_) {
            underrun_episode_ = true;
            LOGW("underrun: got %zu/%zu bytes, ring empty, event_thread on cpu %d",
                 got, len, sched_getcpu());
        }
    } else {
        underrun_episode_ = false;
    }

    const int frames_this_buf = (got > 0) ? (int)(got / (size_t)frame) : 0;

    int fade_out_left  = fade_out_remaining_.load(std::memory_order_relaxed);
    int fade_out_total = fade_out_total_.load(std::memory_order_relaxed);
    if (fade_out_left > 0) {
        if (frames_this_buf == 0 || fade_out_total <= 0) {
            fade_out_remaining_.store(0, std::memory_order_relaxed);
            write_silence(buf, len);
            return;
        }
        int apply    = std::min(fade_out_left, frames_this_buf);
        int pos_base = fade_out_total - fade_out_left;
        const float inv_total = 1.0f / (float)fade_out_total;

        for (int i = 0; i < apply; ++i) {
            float scale = smooth_fade_out_gain((float)(pos_base + i) * inv_total);
            scale_frame_samples(buf + (size_t)i * frame, bps, ch, scale);
        }
        if (apply < frames_this_buf) {
            write_silence(buf + (size_t)apply * frame, len - (size_t)apply * frame);
        }

        fade_out_remaining_.fetch_sub(apply, std::memory_order_relaxed);
        if (fade_out_remaining_.load(std::memory_order_relaxed) <= 0)
            fade_out_remaining_.store(0, std::memory_order_relaxed);
    }

    int fade_in_left  = fade_in_remaining_.load(std::memory_order_relaxed);
    int fade_in_total = fade_in_total_.load(std::memory_order_relaxed);
    if (fade_in_left > 0 && frames_this_buf > 0 && fade_out_left == 0 && fade_in_total > 0) {
        int apply    = std::min(fade_in_left, frames_this_buf);
        int pos_base = fade_in_total - fade_in_left;
        const float inv_total = 1.0f / (float)fade_in_total;

        for (int i = 0; i < apply; ++i) {
            float scale = smooth_fade_in_gain((float)(pos_base + i) * inv_total);
            scale_frame_samples(buf + (size_t)i * frame, bps, ch, scale);
        }

        fade_in_remaining_.fetch_sub(apply, std::memory_order_relaxed);
    }

    if (got > 0 && fade_in_remaining_.load(std::memory_order_relaxed) <= 0) {
        audible_.store(true, std::memory_order_relaxed);
    }
}

void UsbAudioEnhancedDriver::transfer_callback(libusb_transfer* transfer) {
    auto* drv = static_cast<UsbAudioEnhancedDriver*>(transfer->user_data);
    if (!drv || drv->stop_requested_.load(std::memory_order_relaxed) ||
        transfer->status == LIBUSB_TRANSFER_CANCELLED ||
        transfer->status == LIBUSB_TRANSFER_NO_DEVICE) {
        if (drv) drv->active_transfers_.fetch_sub(1, std::memory_order_acq_rel);
        return;
    }

    const int ch          = std::max(1, drv->current_format_.channels);
    const int frame       = std::max(1, drv->current_format_.bytes_per_sample) * ch;
    const int max_per_pkt = (int)transfer->length / std::max(1, transfer->num_iso_packets);

    double s_per_u = drv->actual_samples_per_uframe_.load(std::memory_order_relaxed);

    size_t total_bytes = 0;
    for (int p = 0; p < transfer->num_iso_packets; p++) {
        drv->sample_accumulator_ += s_per_u;
        int num_s = (int)drv->sample_accumulator_;
        drv->sample_accumulator_ -= (double)num_s;

        int pkt = num_s * frame;
        if (pkt > max_per_pkt) pkt = max_per_pkt;
        if (pkt < frame) pkt = frame;
        pkt = (pkt / frame) * frame;
        if (pkt == 0) pkt = frame;

        // ЗАЩИТА: не даём выйти за границу буфера transfer->length!
        if (total_bytes + (size_t)pkt > (size_t)transfer->length) {
            pkt = (int)((size_t)transfer->length - total_bytes);
            pkt = (pkt / frame) * frame;
        }

        transfer->iso_packet_desc[p].length = (unsigned)pkt;
        total_bytes += (size_t)pkt;
    }

    drv->fill_transfer_buffer(transfer->buffer, total_bytes);

    int ret = libusb_submit_transfer(transfer);
    if (ret < 0) {
        LOGE("transfer_callback: resubmit failed: %s (status=%d)", libusb_error_name(ret), transfer->status);
        drv->active_transfers_.fetch_sub(1, std::memory_order_acq_rel);
    }
}

void UsbAudioEnhancedDriver::feedback_callback(libusb_transfer* transfer) {
    auto* drv = static_cast<UsbAudioEnhancedDriver*>(transfer->user_data);
    if (!drv || drv->stop_requested_.load(std::memory_order_relaxed) ||
        transfer->status == LIBUSB_TRANSFER_CANCELLED ||
        transfer->status == LIBUSB_TRANSFER_NO_DEVICE) {
        if (drv) drv->active_transfers_.fetch_sub(1, std::memory_order_acq_rel);
        return;
    }

    if (transfer->status == LIBUSB_TRANSFER_COMPLETED) {
        drv->process_feedback_data(
                transfer->buffer,
                (int)transfer->iso_packet_desc[0].actual_length);
    }

    if (libusb_submit_transfer(transfer) < 0) {
        drv->active_transfers_.fetch_sub(1, std::memory_order_acq_rel);
    }
}

bool UsbAudioEnhancedDriver::set_volume(int pct) {
    if (!handle_) return false;
    if (pct < 0)   pct = 0;
    if (pct > 100) pct = 100;

    uint16_t vol = (uint16_t)((pct * 65535) / 100);
    uint8_t  data[2] = {(uint8_t)(vol & 0xFF), (uint8_t)(vol >> 8)};

    uint16_t wValue = (uint16_t)(0x0200 | 0x01);
    uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)ac_interface_);

    int r = libusb_control_transfer(handle_,
                                    0x21, UAC1_SET_CUR, wValue, wIndex, data, 2, 250);
    if (r == 2) { LOGI("Volume=%d%%", pct); return true; }

    r = libusb_control_transfer(handle_,
                                0x21, UAC2_CS_CUR, wValue, wIndex, data, 2, 250);
    if (r == 2) { LOGI("Volume=%d%% (UAC2)", pct); return true; }

    LOGE("set_volume failed: %s", libusb_error_name(r));
    return false;
}

int UsbAudioEnhancedDriver::get_volume() {
    if (!handle_) return 50;

    uint16_t wValue = (uint16_t)(0x0200 | 0x01);
    uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)ac_interface_);
    uint8_t  data[2] = {0, 0};

    int r = libusb_control_transfer(handle_,
                                    0xA1, UAC1_GET_CUR, wValue, wIndex, data, 2, 250);
    if (r == 2) {
        uint16_t vol = (uint16_t)(data[0] | (data[1] << 8));
        return (int)((vol * 100) / 65535);
    }
    return 50;
}

bool UsbAudioEnhancedDriver::set_hw_mute(bool mute) {
    if (!handle_ || feature_unit_id_ == 0) return false;

    if (!mute && hw_muted_.load()) sleep_ms(60);

    uint8_t data = mute ? 1 : 0;
    const uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)ac_interface_);
    int r = 0;
    bool ok = false;
    for (int ch = 0; ch <= 2; ++ch) {
        const uint16_t wValue = (uint16_t)((0x01 << 8) | ch);
        r = libusb_control_transfer(handle_, 0x21, UAC2_CS_CUR, wValue, wIndex, &data, 1, 150);
        if (r == 1) {
            ok = true;
            if (ch == 0) break;
        }
    }

    if (ok) {
        hw_muted_.store(mute);
        LOGI("set_hw_mute: %s (FU %d, AC iface %d)", mute ? "ON" : "OFF",
             (int)feature_unit_id_, ac_interface_);
        return true;
    }

    LOGW("set_hw_mute(%s) failed: %s — device may not support MUTE_CONTROL",
         mute ? "true" : "false", libusb_error_name(r));
    return false;
}

// Снимает аппаратный MUTE и остаточную аттенюацию Android (UAC FeatureUnit
// Volume, часто -25..-35 dB) на ВСЕХ найденных каналах. Вызывать только когда
// event_thread_ не запущен, чтобы не конкурировать за события libusb.
bool UsbAudioEnhancedDriver::ensure_hw_unmuted_and_unity() {
    if (!handle_ || feature_unit_id_ == 0) return false;

    const UsbFeatureUnit* fu = parser_ ? parser_->get_feature_unit(feature_unit_id_)
                                       : nullptr;
    const uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)ac_interface_);
    const uint8_t set_req = (uac_version_ == 2) ? UAC2_CS_CUR : UAC1_SET_CUR;
    const uint8_t get_req = (uac_version_ == 2) ? UAC2_CS_CUR : UAC1_GET_CUR;

    // 1. Размьючиваем ВСЕ поддерживаемые каналы (ch=0 Master, ch=1 L, ch=2 R).
    //    Без раннего break: на донглах с двойным CS43198 master может не
    //    поддерживаться, а каналы L/R мьютятся независимо.
    const uint8_t mute_mask = (fu && fu->mute_mask != 0) ? fu->mute_mask : 0x07;
    uint8_t unmute_val = 0;
    bool unmuted_any = false;
    for (int ch = 0; ch <= 2; ++ch) {
        if ((mute_mask & (1u << ch)) == 0) continue;
        const uint16_t wValue = (uint16_t)((0x01 << 8) | ch);
        int r = libusb_control_transfer(handle_, 0x21, set_req, wValue, wIndex,
                                        &unmute_val, 1, 300);
        if (r == 1) {
            unmuted_any = true;
            LOGI("ensure_hw_unmuted: FU %d ch=%d unmuted OK", (int)feature_unit_id_, ch);
        }
    }
    hw_muted_.store(false);

    // 2. Снимаем остаточную программную аттенюацию Android на UAC Feature Unit
    //    (0 dB unity, никогда не бустим выше 0 dB).
    const uint8_t vol_mask = (fu && fu->vol_mask != 0) ? fu->vol_mask : 0x07;
    for (int ch = 0; ch <= 2; ++ch) {
        if ((vol_mask & (1u << ch)) == 0) continue;
        const uint16_t wValue = (uint16_t)((0x02 << 8) | ch);

        uint8_t cur_buf[2] = {};
        int rc = libusb_control_transfer(handle_, 0xA1, get_req, wValue, wIndex,
                                         cur_buf, 2, 300);
        if (rc != 2) continue;

        const int16_t cur_db = (int16_t)(cur_buf[0] | (cur_buf[1] << 8));
        int16_t min_db = -32767, max_db = 0;

        if (uac_version_ == 2) {
            uint8_t rng[2 + 6] = {};
            int rr = libusb_control_transfer(handle_, 0xA1, UAC2_CS_RANGE, wValue,
                                             wIndex, rng, sizeof(rng), 300);
            if (rr >= 8) {
                min_db = (int16_t)(rng[2] | (rng[3] << 8));
                max_db = (int16_t)(rng[4] | (rng[5] << 8));
            }
        } else {
            uint8_t b[2] = {};
            if (libusb_control_transfer(handle_, 0xA1, 0x82 /*GET_MIN*/, wValue,
                                        wIndex, b, 2, 300) == 2)
                min_db = (int16_t)(b[0] | (b[1] << 8));
            if (libusb_control_transfer(handle_, 0xA1, 0x83 /*GET_MAX*/, wValue,
                                        wIndex, b, 2, 300) == 2)
                max_db = (int16_t)(b[0] | (b[1] << 8));
        }

        int16_t target = 0;
        if (target > max_db) target = max_db;
        if (target < min_db) target = min_db;

        LOGI("FU %d ch=%d vol cur=%.2f dB [min=%.2f, max=%.2f] -> target=%.2f dB",
             (int)feature_unit_id_, ch, cur_db / 256.0, min_db / 256.0,
             max_db / 256.0, target / 256.0);

        if (cur_db != target) {
            uint8_t vbuf[2] = { (uint8_t)(target & 0xFF),
                                (uint8_t)((target >> 8) & 0xFF) };
            int r = libusb_control_transfer(handle_, 0x21, set_req, wValue, wIndex,
                                            vbuf, 2, 300);
            if (r != 2) {
                LOGW("ensure_hw_unmuted: FU %d ch=%d volume SET failed: %s",
                     (int)feature_unit_id_, ch, libusb_error_name(r));
            }
        }
    }

    return unmuted_any;
}