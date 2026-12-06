// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "video-decoder.h"

#include <jni.h>

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>

#include <chiaki/time.h>

#include <string.h>
#include <unistd.h>

// Dropping a frame damages every frame built on it, so a decoder that is briefly
// behind (a burst after a network stall) is worth waiting for.
#define INPUT_BUFFER_TIMEOUT_MS 40
// Frames are returned as soon as they exist; the timeout only bounds how long a
// shutdown can go unnoticed.
#define OUTPUT_BUFFER_TIMEOUT_MS 100

static void *android_chiaki_video_decoder_output_thread_func(void *user);

ChiakiErrorCode android_chiaki_video_decoder_init(AndroidChiakiVideoDecoder *decoder, ChiakiLog *log, int32_t target_width, int32_t target_height, ChiakiCodec codec, uint32_t fps)
{
	decoder->log = log;
	decoder->codec = NULL;
	decoder->window = NULL;
	decoder->timestamp_cur = 0;
	decoder->target_width = target_width;
	decoder->target_height = target_height;
	decoder->target_codec = codec;
	decoder->shutdown_output = false;
	decoder->stats_bytes = 0;
	decoder->stats_frames = 0;
	decoder->target_fps = (int32_t)fps;
	decoder->output_transfer = 0;
	decoder->codec_failed = false;
	decoder->need_idr = false;
	decoder->last_recover_ms = 0;
	return chiaki_mutex_init(&decoder->codec_mutex, false);
}

// Caller must hold codec_mutex and keeps it throughout, join included: the output thread
// never takes it (shutdown_output is atomic), and nobody else can start a second kill
// of the same codec or use it while it goes away. The receiver thread can kill too now
// (recovery in video_sample), so the lock must not be dropped half-way.
static void kill_decoder_locked(AndroidChiakiVideoDecoder *decoder)
{
	decoder->shutdown_output = true;
	ssize_t codec_buf_index = AMediaCodec_dequeueInputBuffer(decoder->codec, 1000);
	if(codec_buf_index >= 0)
	{
		CHIAKI_LOGI(decoder->log, "Video Decoder sending EOS buffer");
		AMediaCodec_queueInputBuffer(decoder->codec, (size_t)codec_buf_index, 0, 0, decoder->timestamp_cur++, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
	}
	else
		CHIAKI_LOGE(decoder->log, "Failed to get input buffer for shutting down Video Decoder!");

	AMediaCodec_stop(decoder->codec);

	chiaki_thread_join(&decoder->output_thread, NULL);

	AMediaCodec_delete(decoder->codec);
	decoder->codec = NULL;
	decoder->shutdown_output = false;
	// One reference was taken per surface; without this each rotation or trip to
	// the background keeps the old one alive.
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
}

static void kill_decoder(AndroidChiakiVideoDecoder *decoder)
{
	chiaki_mutex_lock(&decoder->codec_mutex);
	kill_decoder_locked(decoder);
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

void android_chiaki_video_decoder_fini(AndroidChiakiVideoDecoder *decoder)
{
	if(decoder->codec)
		kill_decoder(decoder);
	chiaki_mutex_fini(&decoder->codec_mutex);
}

// Tells the compositor the stream rate so 90/120 Hz panels can pick a matching mode.
static void apply_frame_rate(AndroidChiakiVideoDecoder *decoder)
{
	if(!decoder->window || decoder->target_fps <= 0)
		return;
	if(ANativeWindow_setFrameRate(decoder->window, (float)decoder->target_fps,
			ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) != 0)
		CHIAKI_LOGW(decoder->log, "Failed to set the surface frame rate");
}

// Creates, configures and starts decoder->codec. Low latency keys and the HDR profile are
// hints; if a decoder rejects them the caller tries again without.
static bool open_codec(AndroidChiakiVideoDecoder *decoder, const char *mime, bool low_latency, bool hdr_hints)
{
	decoder->codec = AMediaCodec_createDecoderByType(mime);
	if(!decoder->codec)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create AMediaCodec for mime type %s", mime);
		return false;
	}

	AMediaFormat *format = AMediaFormat_new();
	AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height);
	if(low_latency)
	{
		AMediaFormat_setInt32(format, "low-latency", 1);
		AMediaFormat_setInt32(format, "priority", 0); // realtime
		// Qualcomm decoders; unknown keys are ignored elsewhere.
		AMediaFormat_setInt32(format, "vendor.qti-ext-dec-low-latency.enable", 1);
	}
	if(hdr_hints)
	{
		// Main10 so the decoder sets up a 10-bit path from the start. No colour keys: the
		// console may still send SDR (HDR off on the console, or an SDR game), and the
		// colour description in the bitstream has to win then.
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_PROFILE, 2); // HEVCProfileMain10
	}

	media_status_t r = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	AMediaFormat_delete(format);
	if(r == AMEDIA_OK)
		r = AMediaCodec_start(decoder->codec);
	if(r != AMEDIA_OK)
	{
		CHIAKI_LOGW(decoder->log, "Failed to start video decoder (low latency %d, HDR hints %d): %d", (int)low_latency, (int)hdr_hints, (int)r);
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
		return false;
	}
	return true;
}

/**
 * Creates and starts the codec on decoder->window, which the caller has set. Caller holds
 * codec_mutex. On failure the window is released and decoder->codec stays NULL.
 */
static bool start_codec_locked(AndroidChiakiVideoDecoder *decoder)
{
	const char *mime = chiaki_codec_is_h265(decoder->target_codec) ? "video/hevc" : "video/avc";
	CHIAKI_LOGI(decoder->log, "Initializing decoder with mime %s", mime);

	bool hdr = chiaki_codec_is_hdr(decoder->target_codec);
	decoder->output_transfer = 0;
	decoder->codec_failed = false;
	if(!open_codec(decoder, mime, true, hdr)
		&& !open_codec(decoder, mime, false, hdr)
		&& !(hdr && open_codec(decoder, mime, true, false))
		&& !(hdr && open_codec(decoder, mime, false, false)))
		goto error_surface;
	apply_frame_rate(decoder);

	ChiakiErrorCode err = chiaki_thread_create(&decoder->output_thread, android_chiaki_video_decoder_output_thread_func, decoder);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create output thread for AMediaCodec");
		goto error_codec;
	}

	// A codec opened in the middle of a stream starts on whatever frame comes next,
	// usually not a keyframe: ask the console for one (see video_sample).
	decoder->need_idr = decoder->timestamp_cur > 0;
	return true;

error_codec:
	AMediaCodec_delete(decoder->codec);
	decoder->codec = NULL;

error_surface:
	ANativeWindow_release(decoder->window);
	decoder->window = NULL;
	return false;
}

/**
 * The output thread hit a codec error and stopped. Tear the codec down and start a new
 * one on the same window. Caller holds codec_mutex.
 */
static void recover_codec_locked(AndroidChiakiVideoDecoder *decoder)
{
	CHIAKI_LOGW(decoder->log, "Video decoder failed, starting a new one");
	ANativeWindow *window = decoder->window;
	if(window)
		ANativeWindow_acquire(window); // kill_decoder_locked releases the decoder's reference
	kill_decoder_locked(decoder);
	if(!window)
		return;
	decoder->window = window;
	start_codec_locked(decoder);
}

void android_chiaki_video_decoder_set_surface(AndroidChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface)
{
	chiaki_mutex_lock(&decoder->codec_mutex);

	if(!surface)
	{
		// kill_decoder_locked() gives the mutex back held, so unlock on both paths.
		if(decoder->codec)
		{
			kill_decoder_locked(decoder);
			CHIAKI_LOGI(decoder->log, "Decoder shut down after surface was removed");
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	// A codec that failed is not worth keeping for the new surface: start over.
	if(decoder->codec && decoder->codec_failed)
		kill_decoder_locked(decoder);

	if(decoder->codec)
	{
		CHIAKI_LOGI(decoder->log, "Video decoder already initialized, swapping surface");
		ANativeWindow *new_window = ANativeWindow_fromSurface(env, surface);
		if(!new_window || AMediaCodec_setOutputSurface(decoder->codec, new_window) != AMEDIA_OK)
		{
			CHIAKI_LOGE(decoder->log, "Failed to swap the video surface");
			if(new_window)
				ANativeWindow_release(new_window);
			goto beach;
		}
		ANativeWindow_release(decoder->window);
		decoder->window = new_window;
		apply_frame_rate(decoder);
		goto beach;
	}

	decoder->window = ANativeWindow_fromSurface(env, surface);
	if(!decoder->window)
	{
		// A Surface that was already released: nothing to decode into.
		CHIAKI_LOGE(decoder->log, "Video surface has no native window");
		goto beach;
	}
	start_codec_locked(decoder);

beach:
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

bool android_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, void *user)
{
	bool r = true;
	AndroidChiakiVideoDecoder *decoder = user;
	decoder->stats_bytes += buf_size;
	chiaki_mutex_lock(&decoder->codec_mutex);

	if(decoder->codec && decoder->codec_failed)
	{
		// At most once a second: a codec that fails again right away is not rebuilt
		// on every frame.
		uint64_t now = chiaki_time_now_monotonic_ms();
		if(now - decoder->last_recover_ms < 1000)
		{
			r = false;
			goto beach;
		}
		decoder->last_recover_ms = now;
		recover_codec_locked(decoder);
	}

	if(!decoder->codec)
	{
		// Dropped: say so, so the frame is not taken as a reference.
		CHIAKI_LOGE(decoder->log, "Received video data, but decoder is not initialized!");
		r = false;
		goto beach;
	}

	while(buf_size > 0)
	{
		ssize_t codec_buf_index = AMediaCodec_dequeueInputBuffer(decoder->codec, INPUT_BUFFER_TIMEOUT_MS * 1000);
		if(codec_buf_index < 0)
		{
			CHIAKI_LOGE(decoder->log, "Failed to get input buffer");
			r = false;
			goto beach;
		}

		size_t codec_buf_size;
		uint8_t *codec_buf = AMediaCodec_getInputBuffer(decoder->codec, (size_t)codec_buf_index, &codec_buf_size);
		size_t codec_sample_size = buf_size;
		if(codec_sample_size > codec_buf_size)
		{
			//CHIAKI_LOGD(decoder->log, "Sample is bigger than buffer, splitting");
			codec_sample_size = codec_buf_size;
		}
		if(!codec_buf || codec_sample_size == 0)
		{
			// Nothing to copy into: without this the loop below never advances and
			// spins forever holding codec_mutex, which also wedges the audio thread.
			CHIAKI_LOGE(decoder->log, "Video decoder returned an unusable input buffer");
			r = false;
			goto beach;
		}
		memcpy(codec_buf, buf, codec_sample_size);
		// timestamp just raised by 1 for maximum realtime
		media_status_t qr = AMediaCodec_queueInputBuffer(decoder->codec, (size_t)codec_buf_index, 0, codec_sample_size, decoder->timestamp_cur++, 0);
		if(qr != AMEDIA_OK)
		{
			// The frame did not reach the decoder: must not count as a reference.
			CHIAKI_LOGE(decoder->log, "AMediaCodec_queueInputBuffer() failed: %d", (int)qr);
			r = false;
		}
		buf += codec_sample_size;
		buf_size -= codec_sample_size;
	}

	if(decoder->need_idr)
	{
		// Fed, but reported as unusable once, which makes the receiver ask for a keyframe.
		decoder->need_idr = false;
		r = false;
	}

beach:
	chiaki_mutex_unlock(&decoder->codec_mutex);
	return r;
}

static void *android_chiaki_video_decoder_output_thread_func(void *user)
{
	AndroidChiakiVideoDecoder *decoder = user;
	bool transfer_checked = false;

	while(1)
	{
		AMediaCodecBufferInfo info;
		ssize_t status = AMediaCodec_dequeueOutputBuffer(decoder->codec, &info, OUTPUT_BUFFER_TIMEOUT_MS * 1000);
		if(status >= 0)
		{
			AMediaCodec_releaseOutputBuffer(decoder->codec, (size_t)status, info.size != 0);
			if(info.size != 0)
				decoder->stats_frames++;
			// Not every decoder announces the colour in a format change; ask once the
			// first picture is out. -1 means the decoder does not report it at all.
			if(info.size != 0 && !transfer_checked)
			{
				transfer_checked = true;
				if(decoder->output_transfer == 0)
				{
					AMediaFormat *format = AMediaCodec_getOutputFormat(decoder->codec);
					int32_t transfer = 0;
					if(format && AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_COLOR_TRANSFER, &transfer) && transfer > 0)
						decoder->output_transfer = transfer;
					else
						decoder->output_transfer = -1;
					if(format)
						AMediaFormat_delete(format);
				}
			}
			if(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
			{
				CHIAKI_LOGI(decoder->log, "AMediaCodec reported EOS");
				break;
			}
		}
		else
		{
			if(decoder->shutdown_output)
			{
				CHIAKI_LOGI(decoder->log, "Video Decoder Output Thread detected shutdown after reported error");
				break;
			}
			if(status != AMEDIACODEC_INFO_TRY_AGAIN_LATER
					&& status != AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED
					&& status != AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED)
			{
				CHIAKI_LOGE(decoder->log, "Video decoder output error: %d", (int)status);
				// video_sample() replaces the codec on the next frame.
				decoder->codec_failed = true;
				break;
			}
			if(status == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED)
			{
				// Records the colour standard, range and transfer the decoder detected.
				AMediaFormat *format = AMediaCodec_getOutputFormat(decoder->codec);
				if(format)
				{
					CHIAKI_LOGI(decoder->log, "Video output format: %s", AMediaFormat_toString(format));
					int32_t transfer = 0;
					if(AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_COLOR_TRANSFER, &transfer))
						decoder->output_transfer = transfer;
					AMediaFormat_delete(format);
				}
			}
			// A permanent codec error returns immediately, every time: without a
			// sleep this loop burns a core at 100% until the session ends.
			usleep(1000);
		}
	}

	CHIAKI_LOGI(decoder->log, "Video Decoder Output Thread exiting");

	return NULL;
}
uint64_t android_chiaki_video_decoder_get_bytes(AndroidChiakiVideoDecoder *decoder)
{
	return decoder->stats_bytes;
}

int32_t android_chiaki_video_decoder_get_output_transfer(AndroidChiakiVideoDecoder *decoder)
{
	return decoder->output_transfer;
}

uint64_t android_chiaki_video_decoder_get_frames(AndroidChiakiVideoDecoder *decoder)
{
	return decoder->stats_frames;
}
