#include "AudioMetadata.h"
#include <cstring>
#include <android/log.h>
#include <algorithm>
#include <sys/stat.h>
#include <dirent.h>
#include <unistd.h>
#include <fstream>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <climits>
#include <memory>

extern "C" {
#include <libavutil/replaygain.h>
#include <libavcodec/packet.h>
}

// Добавляем недостающие заголовки TagLib
#include <apefile.h>
#include <wavpackfile.h>
#include <vorbisfile.h>
#include <opusfile.h>
#include <asffile.h>
#include <apetag.h>  // Для APE::Tag
#include <textidentificationframe.h>

#define LOG_TAG "AudioMetadata"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Вспомогательная функция для получения имени файла без расширения
static std::string getFileNameWithoutExtension(const std::string& filepath) {
    size_t lastSlash = filepath.find_last_of("/\\");
    std::string filename = (lastSlash != std::string::npos) ?
                           filepath.substr(lastSlash + 1) : filepath;

    size_t lastDot = filename.find_last_of('.');
    if (lastDot != std::string::npos) {
        return filename.substr(0, lastDot);
    }
    return filename;
}

// Вспомогательная функция для приведения к нижнему регистру
static std::string toLower(const std::string& str) {
    std::string result = str;
    std::transform(result.begin(), result.end(), result.begin(),
                   [](unsigned char c){ return std::tolower(c); });
    return result;
}

// Вспомогательная функция для обрезки строк
static std::string trim(const std::string& str) {
    size_t start = 0;
    size_t end = str.length();

    while (start < end && std::isspace(static_cast<unsigned char>(str[start]))) start++;
    while (end > start && std::isspace(static_cast<unsigned char>(str[end - 1]))) end--;

    return str.substr(start, end - start);
}

AudioMetadataScanner::AudioMetadataScanner() {
    av_log_set_level(AV_LOG_ERROR);
}

AudioMetadataScanner::~AudioMetadataScanner() {
}

bool AudioMetadataScanner::endsWithIgnoreCase(const std::string& str, const std::string& suffix) {
    if (str.length() < suffix.length()) return false;

    std::string strLower = toLower(str);
    std::string suffixLower = toLower(suffix);

    return strLower.compare(strLower.length() - suffixLower.length(),
                            suffixLower.length(), suffixLower) == 0;
}

void AudioMetadataScanner::getBasicFileInfo(const std::string& filepath, AudioMetadataNative& metadata) {
    struct stat fileStat;
    if (stat(filepath.c_str(), &fileStat) == 0) {
        metadata.lastModified = fileStat.st_mtime;
        metadata.fileSize = fileStat.st_size;
    }
}

AudioMetadataNative AudioMetadataScanner::scanFile(const std::string& filepath) {
    AudioMetadataNative metadata;
    metadata.path = filepath;

    // Получаем базовую информацию о файле
    getBasicFileInfo(filepath, metadata);

    // Попробуем использовать TagLib для извлечения обложки (более надежно)
    metadata.coverData = extractCoverWithTagLib(filepath);
    if (!metadata.coverData.empty()) {
        metadata.coverMimeType = detectMimeType(metadata.coverData.data(), metadata.coverData.size());
    }

    // Используем FFmpeg для получения технической информации и метаданных
    AVFormatContext* fmtCtx = nullptr;
    AVCodecParameters* codecPar = nullptr;
    const AVCodec* codec = nullptr;

    // Открываем файл
    if (avformat_open_input(&fmtCtx, filepath.c_str(), nullptr, nullptr) < 0) {
        LOGE("Cannot open file with FFmpeg: %s", filepath.c_str());
        // Если FFmpeg не открыл файл, все равно возвращаем то, что есть
        if (metadata.title.empty()) {
            metadata.title = getFileNameWithoutExtension(filepath);
        }
        return metadata;
    }

    // Получаем информацию о потоках
    if (avformat_find_stream_info(fmtCtx, nullptr) < 0) {
        LOGW("Cannot find stream info: %s", filepath.c_str());
        avformat_close_input(&fmtCtx);
        return metadata;
    }

    // Ищем аудио поток
    int audioStreamIndex = -1;
    for (unsigned int i = 0; i < fmtCtx->nb_streams; i++) {
        AVStream* stream = fmtCtx->streams[i];
        if (!stream || !stream->codecpar) continue;

        if (stream->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
            audioStreamIndex = i;
            codecPar = stream->codecpar;
            break;
        }
    }

    if (audioStreamIndex == -1 || !codecPar) {
        LOGW("No audio stream found or codecpar is null: %s", filepath.c_str());
        avformat_close_input(&fmtCtx);
        return metadata;
    }

    // Получаем кодеки
    codec = avcodec_find_decoder(codecPar->codec_id);
    if (!codec) {
        LOGW("Unsupported codec: %s", filepath.c_str());
        avformat_close_input(&fmtCtx);
        return metadata;
    }

    // Заполняем техническую информацию
    metadata.sampleRate = codecPar->sample_rate;
    metadata.channels = codecPar->ch_layout.nb_channels;

    // Битовая глубина
    // FIX: av_get_bytes_per_sample(sampleFormat) reflects the CONTAINER FFmpeg
    // decoded into (S32 for both a 24-bit and a genuine 32-bit FLAC -- there's
    // no native 24-bit sample format in FFmpeg), not the file's true encoded
    // bit depth. This is the scanner that populates the library DB, so this
    // is what was showing "32bit" quality badges for actually-24-bit files.
    // codecPar->bits_per_raw_sample carries the true encoded depth when the
    // codec provides it (FLAC does) -- it's present directly on
    // AVCodecParameters, no need to open a full AVCodecContext just for this.
    AVSampleFormat sampleFormat = (AVSampleFormat)codecPar->format;
    if (codecPar->bits_per_raw_sample > 0) {
        metadata.bitDepth = codecPar->bits_per_raw_sample;
    } else if (sampleFormat != AV_SAMPLE_FMT_NONE) {
        metadata.bitDepth = av_get_bytes_per_sample(sampleFormat) * 8;
    } else {
        metadata.bitDepth = 0;
    }

    // Длительность
    if (fmtCtx->duration != AV_NOPTS_VALUE) {
        metadata.durationMs = (fmtCtx->duration * 1000) / AV_TIME_BASE;
    } else if (fmtCtx->streams[audioStreamIndex]->duration != AV_NOPTS_VALUE) {
        AVRational timeBase = fmtCtx->streams[audioStreamIndex]->time_base;
        int64_t duration = fmtCtx->streams[audioStreamIndex]->duration;
        metadata.durationMs = (duration * 1000 * timeBase.num) / timeBase.den;
    } else {
        metadata.durationMs = 0;
    }

    metadata.bitRate = codecPar->bit_rate > 0 ? codecPar->bit_rate : 0;

    // Название кодека
    const char* codecName = avcodec_get_name(codecPar->codec_id);
    if (codecName) {
        metadata.codec = codecName;
    } else {
        metadata.codec = "Unknown";
    }

    // Формат семплов
    if (sampleFormat != AV_SAMPLE_FMT_NONE) {
        const char* fmtName = av_get_sample_fmt_name(sampleFormat);
        if (fmtName) {
            metadata.format = fmtName;
        } else {
            metadata.format = "Unknown";
        }
    } else {
        metadata.format = "Unknown";
    }

    // Получаем метаданные из всех возможных источников
    if (fmtCtx->metadata) {
        parseTags(fmtCtx->metadata, metadata);
    }

    // Ищем метаданные в потоке
    if (fmtCtx->streams[audioStreamIndex]->metadata) {
        parseTags(fmtCtx->streams[audioStreamIndex]->metadata, metadata);
    }

    // Также проверяем метаданные во ВСЕХ потоках
    for (unsigned int i = 0; i < fmtCtx->nb_streams; i++) {
        if (i == (unsigned int)audioStreamIndex) continue;
        AVStream* s = fmtCtx->streams[i];
        // Пропускаем стрим обложки — его title = "Cover" перебивает реальный тег
        if (s->disposition & AV_DISPOSITION_ATTACHED_PIC) continue;
        if (s->metadata) {
            parseTags(s->metadata, metadata);
        }
    }

    // Если обложка не найдена через TagLib, пробуем через FFmpeg.
    // extractCoverFromTags() намеренно не используется: она трактует
    // бинарные данные тега как C-строку (strlen), что обрезает обложку
    // по первому нулевому байту и может читать за пределами буфера.
    if (metadata.coverData.empty()) {
        extractCoverFromStream(fmtCtx, metadata);
    }

    // Закрываем контекст
    avformat_close_input(&fmtCtx);

    // Если заголовок пустой, используем имя файла
    if (metadata.title.empty()) {
        metadata.title = getFileNameWithoutExtension(filepath);
    }

    LOGI("Scanned metadata for: %s, duration: %ld ms, artist: %s, album: %s, cover: %zu bytes",
         filepath.c_str(), metadata.durationMs,
         metadata.artist.c_str(), metadata.album.c_str(),
         metadata.coverData.size());

    return metadata;
}

void AudioMetadataScanner::parseTags(AVDictionary* dict, AudioMetadataNative& metadata) {
    if (!dict) return;

    AVDictionaryEntry* tag = nullptr;
    while ((tag = av_dict_get(dict, "", tag, AV_DICT_IGNORE_SUFFIX))) {
        if (!tag->key || !tag->value) continue;

        std::string key = toLower(tag->key);
        std::string value = trim(tag->value);

        if (key == "title" || key == "titel") {
            metadata.title = value;
        } else if (key == "artist" || key == "album_artist" || key == "album artist" ||
                   key == "performer" || key == "author") {
            if (metadata.artist.empty() || metadata.artist == "Unknown Artist") {
                metadata.artist = value;
            }
        } else if (key == "album") {
            metadata.album = value;
        } else if (key == "genre") {
            metadata.genre = value;
        } else if (key == "comment" || key == "description") {
            metadata.comment = value;
        } else if (key == "composer") {
            metadata.composer = value;
        } else if (key == "date" || key == "year" || key == "original year") {
            metadata.year = value;
        } else if (key == "track" || key == "tracknumber" || key == "track number") {
            metadata.track = value;
        } else if (key == "disc" || key == "discnumber" || key == "disc number") {
            metadata.disc = value;
        } else if (key == "album_artist_sort" || key == "artistsort") {
            if (metadata.artist.empty()) {
                metadata.artist = value;
            }
        } else if (key == "title_sort") {
            if (metadata.title.empty()) {
                metadata.title = value;
            }
        } else if (key == "album_sort") {
            if (metadata.album.empty()) {
                metadata.album = value;
            }
        } else if (key == "albumartist") {
            metadata.album_artist = value;
        } else if (key == "isrc") {
            metadata.isrc = value;
        } else if (key == "encoder") {
            metadata.encoder = value;
        } else if (key == "mood") {
            metadata.mood = value;
        } else if (key == "lyrics") {
            metadata.lyrics = value;
        } else if (key == "lyric") {
            metadata.lyrics = value;
        } else {
            // Сохраняем все остальные теги
            if (!value.empty()) {
                metadata.extraTags[key] = value;
            }
        }
    }
    parseReplayGainDict(dict, metadata.replayGain);
}

static bool parseReplayGainFloat(const std::string& raw, float& out) {
    if (raw.empty()) return false;
    char* endPtr = nullptr;
    double val = std::strtod(raw.c_str(), &endPtr);
    if (endPtr == raw.c_str() || !std::isfinite(val)) return false;
    out = static_cast<float>(val);
    return true;
}

static void applyReplayGainTag(const std::string& rawKey, const std::string& rawVal, ReplayGainTags& rg) {
    std::string key = trim(toLower(rawKey));
    if (key.rfind("txxx:", 0) == 0) {
        key = trim(key.substr(5));
    }
    float val = 0.0f;
    if (key == "replaygain_track_gain") {
        if (parseReplayGainFloat(rawVal, val)) { rg.hasTrackGain = true; rg.trackGainDb = val; }
    } else if (key == "replaygain_album_gain") {
        if (parseReplayGainFloat(rawVal, val)) { rg.hasAlbumGain = true; rg.albumGainDb = val; }
    } else if (key == "replaygain_track_peak") {
        if (parseReplayGainFloat(rawVal, val) && val > 0.0f) { rg.hasTrackPeak = true; rg.trackPeak = val; }
    } else if (key == "replaygain_album_peak") {
        if (parseReplayGainFloat(rawVal, val) && val > 0.0f) { rg.hasAlbumPeak = true; rg.albumPeak = val; }
    }
}

void AudioMetadataScanner::parseReplayGainDict(AVDictionary* dict, ReplayGainTags& rg) {
    if (!dict) return;
    AVDictionaryEntry* tag = nullptr;
    while ((tag = av_dict_get(dict, "", tag, AV_DICT_IGNORE_SUFFIX))) {
        if (!tag->key || !tag->value) continue;
        applyReplayGainTag(tag->key, trim(tag->value), rg);
    }
}

ReplayGainTags AudioMetadataScanner::extractReplayGainFromFormat(
        AVFormatContext* fmtCtx, int audioStreamIndex, const std::string& filepath) {
    ReplayGainTags rg;
    if (!fmtCtx) return rg;

    if (fmtCtx->metadata) {
        parseReplayGainDict(fmtCtx->metadata, rg);
    }
    if (audioStreamIndex >= 0 && static_cast<unsigned int>(audioStreamIndex) < fmtCtx->nb_streams) {
        AVStream* st = fmtCtx->streams[audioStreamIndex];
        if (st) {
            if (st->metadata) parseReplayGainDict(st->metadata, rg);
            if (st->codecpar) {
                const AVPacketSideData* sd = av_packet_side_data_get(
                        st->codecpar->coded_side_data,
                        st->codecpar->nb_coded_side_data,
                        AV_PKT_DATA_REPLAYGAIN);
                if (sd && sd->size >= sizeof(AVReplayGain)) {
                    const auto* avrg = reinterpret_cast<const AVReplayGain*>(sd->data);
                    if (!rg.hasTrackGain && avrg->track_gain != INT32_MIN) {
                        rg.hasTrackGain = true;
                        rg.trackGainDb = static_cast<float>(avrg->track_gain) / 100000.0f;
                    }
                    if (!rg.hasAlbumGain && avrg->album_gain != INT32_MIN) {
                        rg.hasAlbumGain = true;
                        rg.albumGainDb = static_cast<float>(avrg->album_gain) / 100000.0f;
                    }
                    if (!rg.hasTrackPeak && avrg->track_peak > 0) {
                        rg.hasTrackPeak = true;
                        rg.trackPeak = static_cast<float>(avrg->track_peak) / 100000.0f;
                    }
                    if (!rg.hasAlbumPeak && avrg->album_peak > 0) {
                        rg.hasAlbumPeak = true;
                        rg.albumPeak = static_cast<float>(avrg->album_peak) / 100000.0f;
                    }
                }
            }
        }
    }

    // Фолбэк для локальных MP3 с ID3v2 TXXX, если FFmpeg не пробросил TXXX в metadata
    const bool isMp3 = filepath.size() >= 4 &&
                       toLower(filepath.substr(filepath.size() - 4)) == ".mp3";
    if (!rg.hasTrackGain && !rg.hasAlbumGain && isMp3) {
        try {
            TagLib::FileStream stream(filepath.c_str(), true);
            if (stream.isOpen()) {
                TagLib::MPEG::File file(&stream, false);
                if (file.isValid() && file.ID3v2Tag()) {
                    const auto& frames = file.ID3v2Tag()->frameListMap()["TXXX"];
                    for (auto* frame : frames) {
                        auto* txxx = dynamic_cast<TagLib::ID3v2::UserTextIdentificationFrame*>(frame);
                        if (!txxx) continue;
                        std::string desc = txxx->description().to8Bit(true);
                        TagLib::StringList fields = txxx->fieldList();
                        std::string val = (fields.size() >= 2) ? fields[1].to8Bit(true) : "";
                        applyReplayGainTag(desc, trim(val), rg);
                    }
                }
            }
        } catch (...) {}
    }
    return rg;
}

std::string AudioMetadataScanner::detectMimeTypeFromExtension(const std::string& filepath) {
    if (endsWithIgnoreCase(filepath, ".mp3")) return "audio/mpeg";
    if (endsWithIgnoreCase(filepath, ".flac")) return "audio/flac";
    if (endsWithIgnoreCase(filepath, ".m4a") || endsWithIgnoreCase(filepath, ".mp4")) return "audio/mp4";
    if (endsWithIgnoreCase(filepath, ".wav")) return "audio/wav";
    if (endsWithIgnoreCase(filepath, ".aiff") || endsWithIgnoreCase(filepath, ".aif")) return "audio/aiff";
    if (endsWithIgnoreCase(filepath, ".ogg") || endsWithIgnoreCase(filepath, ".oga")) return "audio/ogg";
    if (endsWithIgnoreCase(filepath, ".opus")) return "audio/opus";
    if (endsWithIgnoreCase(filepath, ".wma")) return "audio/x-ms-wma";
    if (endsWithIgnoreCase(filepath, ".ape")) return "audio/x-ape";
    if (endsWithIgnoreCase(filepath, ".wv")) return "audio/x-wavpack";
    if (endsWithIgnoreCase(filepath, ".dsf")) return "audio/dsd";
    if (endsWithIgnoreCase(filepath, ".dff")) return "audio/dsd";
    if (endsWithIgnoreCase(filepath, ".mka")) return "audio/x-matroska";
    if (endsWithIgnoreCase(filepath, ".webm")) return "audio/webm";

    return "application/octet-stream";
}

// Реализация методов для извлечения обложек через TagLib

std::vector<uint8_t> AudioMetadataScanner::extractMP3Cover(TagLib::MPEG::File& file) {
    std::vector<uint8_t> coverData;

    if (file.ID3v2Tag()) {
        const auto& frameList = file.ID3v2Tag()->frameList("APIC");
        if (!frameList.isEmpty()) {
            if (auto* frame = dynamic_cast<TagLib::ID3v2::AttachedPictureFrame*>(frameList.front())) {
                TagLib::ByteVector data = frame->picture();
                coverData.assign(data.data(), data.data() + data.size());
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractFLACCover(TagLib::FLAC::File& file) {
    std::vector<uint8_t> coverData;

    const auto& pictureList = file.pictureList();
    if (!pictureList.isEmpty()) {
        TagLib::ByteVector data = pictureList[0]->data();
        coverData.assign(data.data(), data.data() + data.size());
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractMP4Cover(TagLib::MP4::File& file) {
    std::vector<uint8_t> coverData;

    if (file.tag()) {
        if (auto* mp4Tag = dynamic_cast<TagLib::MP4::Tag*>(file.tag())) {
            const auto& items = mp4Tag->itemMap();
            if (items.contains("covr")) {
                TagLib::MP4::CoverArtList coverArtList = items["covr"].toCoverArtList();
                if (!coverArtList.isEmpty()) {
                    TagLib::ByteVector data = coverArtList.front().data();
                    coverData.assign(data.data(), data.data() + data.size());
                }
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractOGGCover(TagLib::Ogg::File& file) {
    std::vector<uint8_t> coverData;

    if (auto* xiph = dynamic_cast<TagLib::Ogg::XiphComment*>(file.tag())) {
        const auto& pictureList = xiph->pictureList();
        if (!pictureList.isEmpty()) {
            TagLib::ByteVector data = pictureList[0]->data();
            coverData.assign(data.data(), data.data() + data.size());
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractWAVCover(TagLib::RIFF::WAV::File& file) {
    std::vector<uint8_t> coverData;

    if (file.ID3v2Tag()) {
        const auto& frameList = file.ID3v2Tag()->frameList("APIC");
        if (!frameList.isEmpty()) {
            if (auto* frame = dynamic_cast<TagLib::ID3v2::AttachedPictureFrame*>(frameList.front())) {
                TagLib::ByteVector data = frame->picture();
                coverData.assign(data.data(), data.data() + data.size());
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractAIFFCover(TagLib::RIFF::AIFF::File& file) {
    std::vector<uint8_t> coverData;

    if (file.tag()) {
        if (auto* tag = dynamic_cast<TagLib::ID3v2::Tag*>(file.tag())) {
            const auto& frameList = tag->frameList("APIC");
            if (!frameList.isEmpty()) {
                if (auto* frame = dynamic_cast<TagLib::ID3v2::AttachedPictureFrame*>(frameList.front())) {
                    TagLib::ByteVector data = frame->picture();
                    coverData.assign(data.data(), data.data() + data.size());
                }
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractASFCover(TagLib::ASF::File& file) {
    std::vector<uint8_t> coverData;

    if (file.tag()) {
        if (auto* asfTag = dynamic_cast<TagLib::ASF::Tag*>(file.tag())) {
            const auto& attrList = asfTag->attributeListMap();
            if (attrList.contains("WM/Picture")) {
                const auto& pictures = attrList["WM/Picture"];
                if (!pictures.isEmpty()) {
                    const auto& picAttr = pictures.front();
                    TagLib::ASF::Picture asfPic = picAttr.toPicture();
                    if (asfPic.isValid()) {
                        TagLib::ByteVector data = asfPic.picture();
                        coverData.assign(data.data(), data.data() + data.size());
                    }
                }
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractAPECover(TagLib::APE::File& file) {
    std::vector<uint8_t> coverData;

    if (file.APETag()) {
        const auto& itemMap = file.APETag()->itemListMap();
        if (itemMap.contains("Cover Art (Front)")) {
            TagLib::ByteVector data = itemMap["Cover Art (Front)"].binaryData();
            coverData.assign(data.data(), data.data() + data.size());
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractWavPackCover(TagLib::WavPack::File& file) {
    std::vector<uint8_t> coverData;

    if (file.APETag()) {
        const auto& itemMap = file.APETag()->itemListMap();
        if (itemMap.contains("Cover Art (Front)")) {
            TagLib::ByteVector data = itemMap["Cover Art (Front)"].binaryData();
            coverData.assign(data.data(), data.data() + data.size());
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractGenericCover(TagLib::File& file) {
    std::vector<uint8_t> coverData;

    if (!file.tag()) return coverData;

    // Пробуем разные подходы для разных типов тегов
    if (auto* id3v2 = dynamic_cast<TagLib::ID3v2::Tag*>(file.tag())) {
        const auto& frameList = id3v2->frameList("APIC");
        if (!frameList.isEmpty()) {
            if (auto* frame = dynamic_cast<TagLib::ID3v2::AttachedPictureFrame*>(frameList.front())) {
                TagLib::ByteVector data = frame->picture();
                coverData.assign(data.data(), data.data() + data.size());
            }
        }
    }

    return coverData;
}

std::vector<uint8_t> AudioMetadataScanner::extractCoverWithTagLib(const std::string& filepath) {
    std::vector<uint8_t> coverData;

    try {
        auto stream = std::make_unique<TagLib::FileStream>(filepath.c_str(), true);
        if (!stream->isOpen()) {
            return coverData;
        }

        // Определяем тип файла по расширению
        if (endsWithIgnoreCase(filepath, ".mp3")) {
            TagLib::MPEG::File file(stream.get(), false);
            if (file.isValid()) {
                coverData = extractMP3Cover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".flac")) {
            TagLib::FLAC::File file(stream.get(), false);
            if (file.isValid()) {
                coverData = extractFLACCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".m4a") || endsWithIgnoreCase(filepath, ".mp4")) {
            TagLib::MP4::File file(stream.get());
            if (file.isValid()) {
                coverData = extractMP4Cover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".ogg") || endsWithIgnoreCase(filepath, ".oga")) {
            TagLib::Ogg::Vorbis::File file(stream.get());
            if (file.isValid()) {
                coverData = extractOGGCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".opus")) {
            TagLib::Ogg::Opus::File file(stream.get());
            if (file.isValid()) {
                coverData = extractOGGCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".wav")) {
            TagLib::RIFF::WAV::File file(stream.get());
            if (file.isValid()) {
                coverData = extractWAVCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".aiff") || endsWithIgnoreCase(filepath, ".aif")) {
            TagLib::RIFF::AIFF::File file(stream.get());
            if (file.isValid()) {
                coverData = extractAIFFCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".wma")) {
            TagLib::ASF::File file(stream.get());
            if (file.isValid()) {
                coverData = extractASFCover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".ape")) {
            TagLib::APE::File file(stream.get());
            if (file.isValid()) {
                coverData = extractAPECover(file);
            }
        }
        else if (endsWithIgnoreCase(filepath, ".wv")) {
            TagLib::WavPack::File file(stream.get());
            if (file.isValid()) {
                coverData = extractWavPackCover(file);
            }
        }
        else {
            // Универсальный подход для других форматов
            TagLib::FileRef ref(stream.get());
            if (!ref.isNull() && ref.file()) {
                coverData = extractGenericCover(*ref.file());
            }
        }

        // Не доверяем размеру обложки из файла: слишком большие данные
        // отбрасываем, чтобы не раздувать память и БД.
        if (coverData.size() > AudioMetadataNative::MAX_COVER_SIZE) {
            LOGW("Cover too large (%zu bytes), ignoring: %s",
                 coverData.size(), filepath.c_str());
            coverData.clear();
        }

    } catch (const std::exception& e) {
        LOGE("TagLib exception for %s: %s", filepath.c_str(), e.what());
    } catch (...) {
        LOGE("Unknown TagLib exception for %s", filepath.c_str());
    }

    return coverData;
}

bool AudioMetadataScanner::extractCoverFromStream(AVFormatContext* fmtCtx, AudioMetadataNative& metadata) {
    if (!fmtCtx) return false;

    for (unsigned int i = 0; i < fmtCtx->nb_streams; i++) {
        AVStream* stream = fmtCtx->streams[i];
        if (!stream) continue;

        if (stream->disposition & AV_DISPOSITION_ATTACHED_PIC) {
            AVPacket& pkt = stream->attached_pic;
            if (pkt.data && pkt.size > 0 && pkt.size <= AudioMetadataNative::MAX_COVER_SIZE) {
                metadata.coverData.assign(pkt.data, pkt.data + pkt.size);
                metadata.coverMimeType = detectMimeType(pkt.data, pkt.size);

                LOGI("Extracted cover from stream: %zu bytes, type: %s",
                     metadata.coverData.size(), metadata.coverMimeType.c_str());
                return true;
            }
        }
    }
    return false;
}

std::string AudioMetadataScanner::detectMimeType(const uint8_t* data, size_t size) {
    if (!data || size < 4) return "application/octet-stream";

    // Проверка JPEG
    if (size >= 2 && data[0] == 0xFF && data[1] == 0xD8) {
        return "image/jpeg";
    }

    // Проверка PNG
    if (size >= 8 && data[0] == 0x89 && data[1] == 0x50 &&
        data[2] == 0x4E && data[3] == 0x47 &&
        data[4] == 0x0D && data[5] == 0x0A &&
        data[6] == 0x1A && data[7] == 0x0A) {
        return "image/png";
    }

    // Проверка BMP
    if (size >= 2 && data[0] == 0x42 && data[1] == 0x4D) {
        return "image/bmp";
    }

    // Проверка GIF
    if (size >= 6 && data[0] == 0x47 && data[1] == 0x49 &&
        data[2] == 0x46 && data[3] == 0x38 &&
        (data[4] == 0x37 || data[4] == 0x39) && data[5] == 0x61) {
        return "image/gif";
    }

    // Проверка WebP
    if (size >= 12 && data[0] == 0x52 && data[1] == 0x49 &&
        data[2] == 0x46 && data[3] == 0x46 &&
        data[8] == 0x57 && data[9] == 0x45 &&
        data[10] == 0x42 && data[11] == 0x50) {
        return "image/webp";
    }

    return "application/octet-stream";
}

std::vector<uint8_t> AudioMetadataScanner::extractCover(const std::string& filepath,
                                                        std::string* mimeType,
                                                        int* width, int* height) {
    std::vector<uint8_t> empty;

    // Сначала пробуем через TagLib
    std::vector<uint8_t> coverData = extractCoverWithTagLib(filepath);

    if (coverData.empty()) {
        // Если TagLib не нашел, пробуем через FFmpeg
        AVFormatContext* fmtCtx = nullptr;

        if (avformat_open_input(&fmtCtx, filepath.c_str(), nullptr, nullptr) < 0) {
            return empty;
        }

        if (avformat_find_stream_info(fmtCtx, nullptr) < 0) {
            avformat_close_input(&fmtCtx);
            return empty;
        }

        // Ищем обложку в потоках
        for (unsigned int i = 0; i < fmtCtx->nb_streams; i++) {
            AVStream* stream = fmtCtx->streams[i];
            if (!stream) continue;

            if (stream->disposition & AV_DISPOSITION_ATTACHED_PIC) {
                AVPacket& pkt = stream->attached_pic;
                if (pkt.data && pkt.size > 0) {
                    coverData.assign(pkt.data, pkt.data + pkt.size);
                    break;
                }
            }
        }

        avformat_close_input(&fmtCtx);
    }

    if (!coverData.empty()) {
        if (mimeType) {
            *mimeType = detectMimeType(coverData.data(), coverData.size());
        }
        if (width) *width = 0;
        if (height) *height = 0;
    }

    return coverData;
}