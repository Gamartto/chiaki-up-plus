// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_JNI_VIDEO_DECODER_H
#define CHIAKI_JNI_VIDEO_DECODER_H

#include <jni.h>
#include <stdint.h>

#include <chiaki/thread.h>
#include <chiaki/log.h>

typedef struct AMediaCodec AMediaCodec;
typedef struct ANativeWindow ANativeWindow;

typedef struct android_chiaki_video_decoder_t
{
	ChiakiLog *log;
	ChiakiMutex codec_mutex;
	AMediaCodec *codec;
	ANativeWindow *window;
	uint64_t timestamp_cur;
	ChiakiThread output_thread;
	// Read by the output thread without codec_mutex, so the mutex can stay held across
	// the join in kill_decoder_locked().
	_Atomic bool shutdown_output;
	int32_t target_width;
	int32_t target_height;
	ChiakiCodec target_codec;
	// Compressed bytes handed to the decoder, for the effective bitrate readout.
	// Frame rate is deliberately not measured: the console always streams at the
	// configured rate, duplicating frames when the game renders slower, so any
	// client-side counter reports the stream rate and not the game's.
	_Atomic uint64_t stats_bytes;
	_Atomic uint64_t stats_frames; // frames released to the surface
	int32_t target_fps;
	// Transfer function the decoder reports for its output (MediaFormat COLOR_TRANSFER_*):
	// 0 until known, -1 not reported, 3 SDR, 6 PQ (HDR10), 7 HLG. Shown by the overlay.
	_Atomic int32_t output_transfer;
	// Set by the output thread when the codec reports an error and the thread stops;
	// video_sample() then replaces the codec.
	_Atomic bool codec_failed;
	// A codec was (re)created mid-stream: the next sample asks for a keyframe. Under codec_mutex.
	bool need_idr;
	uint64_t last_recover_ms; // under codec_mutex
} AndroidChiakiVideoDecoder;

ChiakiErrorCode android_chiaki_video_decoder_init(AndroidChiakiVideoDecoder *decoder, ChiakiLog *log, int32_t target_width, int32_t target_height, ChiakiCodec codec, uint32_t fps);
void android_chiaki_video_decoder_fini(AndroidChiakiVideoDecoder *decoder);
void android_chiaki_video_decoder_set_surface(AndroidChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface);
bool android_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, void *user);
uint64_t android_chiaki_video_decoder_get_bytes(AndroidChiakiVideoDecoder *decoder);
int32_t android_chiaki_video_decoder_get_output_transfer(AndroidChiakiVideoDecoder *decoder);
uint64_t android_chiaki_video_decoder_get_frames(AndroidChiakiVideoDecoder *decoder);

#endif