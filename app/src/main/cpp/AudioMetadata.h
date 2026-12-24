#pragma once
#include <string>
#include <vector>
#include <map>
#include <jni.h>
#include "DspChain.h"

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/dict.h>
}

// Добавляем TagLib поддержку
#include <tag.h>
#include <fileref.h>
#include <mpegfile.h>
#include <id3v2tag.h>
#include <id3v2frame.h>
#include <attachedpictureframe.h>
#include <flacfile.h>
#include <flacpicture.h>
#include <mp4file.h>
#include <mp4tag.h>
#include <mp4coverart.h>
#include <oggfile.h>
#include <xiphcomment.h>
#include <opusfile.h>
#include <wavfile.h>
#include <aifffile.h>
#include <tfilestream.h>
#include "apefile.h"
#include "asffile.h"
#include <wavpackfile.h>
#include <apefile.h>
#include <asffile.h>
#include <vorbisfile.h>
#include <opusfile.h>
#include <apetag.h>

struct AudioMetadataNative {
    AudioMetadataNative() = default;

    // Основная информация
    std::string path;
    std::string title;
    std::string artist;
    std::string album;
    std::string genre;
    std::string comment;
    std::string composer;
    std::string year;
    std::string track;
    std::string disc;
    std::string album_artist;
    std::string isrc;
    std::string encoder;
    std::string mood;
    std::string lyrics;

    // Техническая информация
    int sampleRate = 0;
    int channels = 0;
    int bitDepth = 0;
    int64_t durationMs = 0;
    int64_t bitRate = 0;
    std::string codec;
    std::string format;

    // Обложка
    std::vector<uint8_t> coverData;
    std::string coverMimeType;
    int coverWidth = 0;
    int coverHeight = 0;

    // Дополнительные метаданные
    std::map<std::string, std::string> extraTags;
    ReplayGainTags replayGain;

    // Временная информация
    int64_t lastModified = 0;
    int64_t fileSize = 0;

    static const size_t MAX_COVER_SIZE = 1024 * 1024 * 5; // Увеличиваем до 5MB
};

class AudioMetadataScanner {
public:
    AudioMetadataScanner();
    ~AudioMetadataScanner();

    // Сканирование одного файла
    AudioMetadataNative scanFile(const std::string& filepath);

    // Извлечение только обложки (основной метод)
    std::vector<uint8_t> extractCover(const std::string& filepath,
                                      std::string* mimeType = nullptr,
                                      int* width = nullptr, int* height = nullptr);

    // Извлечение тегов ReplayGain (FLAC/Ogg/MP3 TXXX и side data)
    static void parseReplayGainDict(AVDictionary* dict, ReplayGainTags& rg);
    static ReplayGainTags extractReplayGainFromFormat(AVFormatContext* fmtCtx,
                                                      int audioStreamIndex,
                                                      const std::string& filepath = "");

private:
    // Получение тегов из словаря AVDictionary
    void parseTags(AVDictionary* dict, AudioMetadataNative& metadata);

    // Извлечение обложки из потока
    bool extractCoverFromStream(AVFormatContext* fmtCtx, AudioMetadataNative& metadata);

    // Определение MIME типа по данным
    std::string detectMimeType(const uint8_t* data, size_t size);

    // Новые методы для TagLib
    std::vector<uint8_t> extractCoverWithTagLib(const std::string& filepath);
    std::string detectMimeTypeFromExtension(const std::string& filepath);

    // Вспомогательные методы
    bool endsWithIgnoreCase(const std::string& str, const std::string& suffix);
    void getBasicFileInfo(const std::string& filepath, AudioMetadataNative& metadata);

    // Быстрое извлечение для конкретных форматов
    std::vector<uint8_t> extractMP3Cover(TagLib::MPEG::File& file);
    std::vector<uint8_t> extractFLACCover(TagLib::FLAC::File& file);
    std::vector<uint8_t> extractMP4Cover(TagLib::MP4::File& file);
    std::vector<uint8_t> extractOGGCover(TagLib::Ogg::File& file);
    std::vector<uint8_t> extractWAVCover(TagLib::RIFF::WAV::File& file);
    std::vector<uint8_t> extractAIFFCover(TagLib::RIFF::AIFF::File& file);
    std::vector<uint8_t> extractASFCover(TagLib::ASF::File& file);
    std::vector<uint8_t> extractAPECover(TagLib::APE::File& file);
    std::vector<uint8_t> extractWavPackCover(TagLib::WavPack::File& file);
    std::vector<uint8_t> extractGenericCover(TagLib::File& file);
};