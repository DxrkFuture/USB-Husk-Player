#pragma once
#include <cstdint>
#include <vector>
#include <string>
#include <memory>
#include <atomic>
#include <mutex>
#include <aaudio/AAudio.h>
#include "config.h"
#include "libusb.h"
#include "UsbAudioDriver.h"

class AudioOutput {
public:
    AudioOutput();
    ~AudioOutput();

    libusb_device_handle* getUsbHandle() const;
    UsbAudioEnhancedDriver* getUsbDriver() const { return usbDriver_.get(); }

    bool setVolume(const std::string& device, int volumePercent);
    int  getVolume(const std::string& device);

    bool    open(const AudioOutputConfig& config);
    void    close();
    void    stopTransfers();
    ssize_t write(const uint8_t* data, size_t size);
    bool    isOpen() const;

    // Унифицированные операции для USB и AAudio
    void flushRingBuffer();
    void resetFade();
    void mute();
    void drainAndMute();

    const std::vector<UsbAudioFormat>* getAvailableFormats() const;
    const UsbAudioFormat* getActualFormat() const;
    int getAAudioDeviceId() const  { return aaudioDeviceId_.load(std::memory_order_acquire); }
    int getAAudioSessionId() const { return aaudioSessionId_.load(std::memory_order_acquire); }
    bool consumeFormatChanged()    { return aaudioFormatChanged_.exchange(false, std::memory_order_acq_rel); }

private:
    libusb_context* usbContext_ = nullptr;
    std::unique_ptr<UsbAudioEnhancedDriver> usbDriver_;

    // ── AAudio (Обычный режим: динамики / Bluetooth) ──────────────────────────
    AAudioStream*                    aaudioStream_ = nullptr;
    UsbAudioFormat                   aaudioFormat_;
    std::unique_ptr<AudioRingBuffer> aaudioRingBuf_;
    std::atomic<bool>                aaudioRunning_{false};
    std::atomic<bool>                aaudioMuted_{false};
    std::atomic<bool>                aaudioFlushPending_{false};
    std::atomic<bool>                aaudioSeekInterrupt_{false};
    std::atomic<bool>                aaudioDisconnected_{false};
    std::atomic<size_t>              aaudioPrebufferBytes_{0};
    std::atomic<int>                 aaudioFadeInRemaining_{0};
    std::atomic<int>                 aaudioFadeInTotal_{0};
    std::atomic<int>                 aaudioFadeOutRemaining_{0};
    std::atomic<int>                 aaudioFadeOutTotal_{0};
    std::atomic<bool>                aaudioAudible_{false};
    std::atomic<int>                aaudioDeviceId_{0};
    std::atomic<int>                aaudioSessionId_{0};
    std::atomic<bool>               aaudioFormatChanged_{false};

    void initAAudioRingAndFade();

    // Защищает aaudioRingBuf_ от гонки writeAAudio() ↔ closeAAudio() ↔ callback
    std::mutex                       aaudioRingMutex_;

    AudioOutputConfig config_;
    std::atomic<bool>       isOpen_{false};
    std::atomic<OutputMode> currentMode_{OutputMode::MODE_LIBUSB};

    bool    openLibUsb();
    void    closeLibUsb();
    ssize_t writeLibUsb(const uint8_t* data, size_t size);
    libusb_device_handle* wrapSysDevice(intptr_t fd);

    bool    openAAudio();
    bool    createAAudioStream(int reqRate, int reqCh, aaudio_format_t reqFmt);
    bool    reopenAAudioOnRouteChange();
    void    closeAAudio();
    ssize_t writeAAudio(const uint8_t* data, size_t size);
    void    muteAAudio();
    void    unmuteAAudio();
    void    drainAndMuteAAudio();

    static aaudio_data_callback_result_t aaudioDataCallback(
            AAudioStream* stream, void* userData, void* audioData, int32_t numFrames);
    static void aaudioErrorCallback(
            AAudioStream* stream, void* userData, aaudio_result_t error);
};